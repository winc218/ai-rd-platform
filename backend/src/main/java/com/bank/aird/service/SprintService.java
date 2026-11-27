package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.*;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.enums.MeetingType;
import com.bank.aird.enums.SprintStatus;
import com.bank.aird.repository.*;
import com.bank.aird.service.acceptance.AcceptanceQueryService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * 迭代服务：CRUD + 故事挂载/迁移（留痕 StorySprintHistory）+ 故事清单（7 列）+ 会议卡点。
 */
@Service
public class SprintService {

    private final SprintRepository sprintRepository;
    private final UserStoryRepository userStoryRepository;
    private final StorySprintHistoryRepository historyRepository;
    private final AcceptanceCriteriaRepository acRepository;
    private final SprintMeetingRepository meetingRepository;
    private final RequirementRepository requirementRepository;
    private final FeatureRepository featureRepository;
    private final AcService acService;
    private final CodeGenerator codeGenerator;
    private final IdGenerator idGenerator;
    private final AcceptanceQueryService acceptanceQueryService;

    public SprintService(SprintRepository sprintRepository,
                         UserStoryRepository userStoryRepository,
                         StorySprintHistoryRepository historyRepository,
                         AcceptanceCriteriaRepository acRepository,
                         SprintMeetingRepository meetingRepository,
                         RequirementRepository requirementRepository,
                         FeatureRepository featureRepository,
                         AcService acService,
                         CodeGenerator codeGenerator,
                         IdGenerator idGenerator,
                         AcceptanceQueryService acceptanceQueryService) {
        this.sprintRepository = sprintRepository;
        this.userStoryRepository = userStoryRepository;
        this.historyRepository = historyRepository;
        this.acRepository = acRepository;
        this.meetingRepository = meetingRepository;
        this.requirementRepository = requirementRepository;
        this.featureRepository = featureRepository;
        this.acService = acService;
        this.codeGenerator = codeGenerator;
        this.idGenerator = idGenerator;
        this.acceptanceQueryService = acceptanceQueryService;
    }

    @Transactional
    public Sprint create(String code, String name, LocalDate startDate, LocalDate endDate, String status) {
        String finalCode = (code == null || code.isBlank())
                ? codeGenerator.nextSprintCode(LocalDate.now().getYear()) : code;
        if (sprintRepository.existsByCode(finalCode)) {
            throw BusinessException.conflict("迭代编号已存在：" + finalCode);
        }
        Sprint sprint = new Sprint();
        sprint.setId(idGenerator.nextId());
        sprint.setCode(finalCode);
        sprint.setName(name);
        sprint.setStartDate(startDate);
        sprint.setEndDate(endDate);
        sprint.setStatus(status == null ? SprintStatus.NOT_STARTED : SprintStatus.valueOf(status));
        sprint.setCreatedAt(Instant.now());
        sprint.setUpdatedAt(Instant.now());
        return sprintRepository.save(sprint);
    }

    @Transactional
    public Sprint update(Long id, String name, LocalDate startDate, LocalDate endDate, String status) {
        Sprint sprint = getOrThrow(id);
        if (name != null) sprint.setName(name);
        if (startDate != null) sprint.setStartDate(startDate);
        if (endDate != null) sprint.setEndDate(endDate);
        if (status != null) sprint.setStatus(SprintStatus.valueOf(status));
        sprint.setUpdatedAt(Instant.now());
        return sprintRepository.save(sprint);
    }

    @Transactional
    public void delete(Long id) {
        Sprint sprint = getOrThrow(id);
        if (userStoryRepository.countBySprintIdAndActiveTrue(id) > 0) {
            throw BusinessException.conflict("该迭代下仍有用户故事，无法删除（请先迁移故事）");
        }
        sprintRepository.delete(sprint);
    }

    /**
     * 故事挂载/迁移（留痕）：fromSprintId 可空=首次挂载。
     */
    @Transactional
    public UserStory assignStory(Long storyId, Long toSprintId, User operator, String reason) {
        UserStory story = userStoryRepository.findById(storyId)
                .orElseThrow(() -> BusinessException.notFound("用户故事不存在: " + storyId));
        Sprint toSprint = getOrThrow(toSprintId);
        if (toSprintId.equals(story.getSprintId())) {
            return story; // 幂等：已属该迭代则跳过
        }
        Long fromSprintId = story.getSprintId();
        story.setSprintId(toSprintId);
        story.setUpdatedAt(Instant.now());
        userStoryRepository.save(story);
        StorySprintHistory history = new StorySprintHistory();
        history.setId(idGenerator.nextId());
        history.setUserStoryId(storyId);
        history.setFromSprintId(fromSprintId);
        history.setToSprintId(toSprintId);
        history.setOperatorId(operator.getId());
        history.setOperatorName(operator.getName());
        history.setOperateTime(Instant.now());
        history.setReason(reason);
        historyRepository.save(history);
        return story;
    }

    /** 从 Backlog 批量拉入（仅处理 sprintId 为空的故事；事务内逐条留痕）。 */
    @Transactional
    public List<String> assignStoriesFromBacklog(Long sprintId, List<Long> storyIds, User operator) {
        List<String> failures = new ArrayList<>();
        for (Long storyId : storyIds) {
            UserStory story = userStoryRepository.findById(storyId).orElse(null);
            if (story == null) {
                failures.add(storyId + ": 故事不存在");
                continue;
            }
            if (story.getSprintId() != null) {
                failures.add(story.getCode() + ": 已属于其他迭代（请走迁移）");
                continue;
            }
            assignStory(storyId, sprintId, operator, "从产品 Backlog 拉入迭代");
        }
        return failures;
    }

    /** 从迭代移除故事（回到 Backlog，留痕 toSprintId=null 用 from 记录）。 */
    @Transactional
    public UserStory removeStory(Long storyId, User operator, String reason) {
        UserStory story = userStoryRepository.findById(storyId)
                .orElseThrow(() -> BusinessException.notFound("用户故事不存在: " + storyId));
        Long fromSprintId = story.getSprintId();
        story.setSprintId(null);
        story.setUpdatedAt(Instant.now());
        userStoryRepository.save(story);
        StorySprintHistory history = new StorySprintHistory();
        history.setId(idGenerator.nextId());
        history.setUserStoryId(storyId);
        history.setFromSprintId(fromSprintId);
        history.setToSprintId(null);
        history.setOperatorId(operator.getId());
        history.setOperatorName(operator.getName());
        history.setOperateTime(Instant.now());
        history.setReason(reason == null ? "移出迭代回到 Backlog" : reason);
        historyRepository.save(history);
        return story;
    }

    /** 迭代故事清单（7 列：编号/名称/所属需求/所属特性/当前阶段/故事点/AC状态）。 */
    public List<Map<String, Object>> listStories(Long sprintId) {
        return userStoryRepository.findBySprintId(sprintId).stream()
                .map(this::toStoryCardVO).toList();
    }

    /**
     * 迭代故事清单里的单行 VO（7 列：编号/名称/所属需求/所属特性/当前阶段/故事点/AC状态）。
     *
     * <h3>开启态多两个字段：{@code gateSatisfied} / {@code priorAccept}（设计 §9 D21 / AC22）</h3>
     * <p>行内那个 {@code 验收 x}/{@code y} 只说"勾过几条"，<b>不区分那次验收发生在开关的哪个状态</b>。
     * 于是有一种情况会让它骗人：<b>10 条全勾过、其中 2 条是关闭期验收的（E 态）</b> →
     * 行显示 {@code 10/10}，⑧ 却拒绝确认。所以开启态必须同屏给出「带依据 a / 待重验收 b」，
     * 两个数由 {@link AcceptanceQueryService#storyGateCounts} 按门禁口径
     * （{@link com.bank.aird.service.acceptance.AcAcceptanceStates#classify} 逐条）算出。</p>
     *
     * <p><b>关闭态一个字段都不加</b>（{@code storyGateCounts} 返回 null）：本仓无全局
     * {@code NON_NULL}、零 {@code @JsonInclude}，多一个 {@code put} 响应就多一个字段，
     * "关掉就是老系统"当场破。</p>
     *
     * @param story 故事
     * @return 展示对象（键集合随开关变化，见方法注释）
     */
    public Map<String, Object> toStoryCardVO(UserStory story) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("storyId", story.getId());
        vo.put("storyCode", story.getCode());
        vo.put("storyTitle", story.getTitle());
        Requirement req = requirementRepository.findById(story.getRequirementId()).orElse(null);
        vo.put("requirementId", story.getRequirementId());
        vo.put("requirementCode", req == null ? "-" : req.getCode());
        vo.put("requirementName", req == null ? "-" : req.getTitle());
        Feature feature = story.getFeatureId() == null ? null
                : featureRepository.findById(story.getFeatureId()).orElse(null);
        vo.put("featureId", story.getFeatureId());
        vo.put("featureCode", feature == null ? "-" : feature.getCode());
        vo.put("featureName", feature == null ? "-" : feature.getName());
        // 当前阶段：故事随所属需求状态机（8 阶段）
        if (req != null) {
            Integer order = req.getStatus().stageOrder();
            vo.put("currentStage", order == null ? req.getStatus().getLabel()
                    : com.bank.aird.enums.MergedStageEnum.byOrder(order).getLabel());
            vo.put("currentStageOrder", order == null ? 9 : order);
        } else {
            vo.put("currentStage", "-");
            vo.put("currentStageOrder", 0);
        }
        vo.put("storyPoint", story.getStoryPoint());
        vo.put("storyPointSource", story.getStoryPointSource());
        long total = acRepository.countByUserStoryId(story.getId());
        long clarified = acRepository.countByUserStoryIdAndStatus(story.getId(), AcStatus.CLARIFIED);
        long accepted = acRepository.findByUserStoryIdOrderByCodeAsc(story.getId()).stream()
                .filter(a -> a.getAcceptedBy() != null).count();
        vo.put("acTotal", total);
        vo.put("acClarified", clarified);
        vo.put("acAccepted", accepted);
        vo.put("acStatus", total > 0 && clarified == total ? "已澄清确认" : "未澄清确认");
        vo.put("allClarified", total > 0 && clarified == total);
        // 开启态才加的两列：行内"验收 x/y"必须与「带依据 a / 待重验收 b」同屏（AC22）
        AcceptanceQueryService.StoryGateCounts gateCounts = acceptanceQueryService.storyGateCounts(story);
        if (gateCounts != null) {
            vo.put("gateSatisfied", gateCounts.gateSatisfied());
            vo.put("priorAccept", gateCounts.priorAccept());
        }
        vo.put("sprintId", story.getSprintId());
        return vo;
    }

    /** 迭代故事点汇总。 */
    public Map<String, Object> summary(Long sprintId) {
        List<UserStory> stories = userStoryRepository.findBySprintId(sprintId);
        int totalPoints = stories.stream().map(UserStory::getStoryPoint)
                .filter(Objects::nonNull).mapToInt(Integer::intValue).sum();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("storyCount", stories.size());
        m.put("totalStoryPoint", totalPoints);
        return m;
    }

    /** 会议卡点登记（计划会/演示会，仅 AC 清单快照）。 */
    @Transactional
    public SprintMeeting recordMeeting(Long sprintId, MeetingType type, List<Map<String, Object>> acSummary,
                                       User operator) {
        SprintMeeting meeting = new SprintMeeting();
        meeting.setId(idGenerator.nextId());
        meeting.setSprintId(sprintId);
        meeting.setMeetingType(type);
        meeting.setMeetingTime(Instant.now());
        meeting.setOperatorId(operator.getId());
        meeting.setOperatorName(operator.getName());
        meeting.setAcSummaryJson(JsonUtil.toJson(acSummary));
        meeting.setCreatedAt(Instant.now());
        return meetingRepository.save(meeting);
    }

    public List<SprintMeeting> listMeetings(Long sprintId) {
        return meetingRepository.findBySprintIdOrderByCreatedAtDesc(sprintId);
    }

    /**
     * 故事迁移留痕（最新在前）。
     *
     * <p><b>排序确定性</b>：用 {@code operateTime DESC, id DESC} 而不是只按时间倒序。
     * {@code operateTime} 是毫秒级 {@code Instant}，同一毫秒内连续两次挂载/迁移会时间相等；
     * 只按时间排序时数据库不保证相等值的顺序，"最新一条"会随机变成旧记录。
     * 加 {@code id DESC} 后，时间相等时后写入的恒在前。</p>
     */
    public List<StorySprintHistory> storyHistory(Long storyId) {
        return historyRepository.findHistoryDesc(storyId);
    }

    public List<Map<String, Object>> listAll() {
        return sprintRepository.findAll().stream()
                .sorted(Comparator.comparing(Sprint::getCreatedAt).reversed())
                .map(s -> {
                    Map<String, Object> vo = new LinkedHashMap<String, Object>();
                    vo.put("id", s.getId());
                    vo.put("code", s.getCode());
                    vo.put("name", s.getName());
                    vo.put("startDate", s.getStartDate());
                    vo.put("endDate", s.getEndDate());
                    vo.put("status", s.getStatus());
                    vo.put("statusLabel", s.getStatus().getLabel());
                    vo.put("summary", summary(s.getId()));
                    return vo;
                }).toList();
    }

    public Sprint getOrThrow(Long id) {
        return sprintRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("迭代不存在: " + id));
    }
}
