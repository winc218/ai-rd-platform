package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.enums.SourceEnum;
import com.bank.aird.enums.TaskTemplateEnum;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.FeatureRepository;
import com.bank.aird.repository.SprintRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户故事服务：在线增删改（故事点/任务模板 ID/牵头人）+ AC 澄清状态聚合。
 */
@Service
public class UserStoryService {

    private final UserStoryRepository userStoryRepository;
    private final AcceptanceCriteriaRepository acRepository;
    private final FeatureRepository featureRepository;
    private final SprintRepository sprintRepository;
    private final CodeGenerator codeGenerator;
    private final UserService userService;
    private final IdGenerator idGenerator;

    public UserStoryService(UserStoryRepository userStoryRepository,
                            AcceptanceCriteriaRepository acRepository,
                            FeatureRepository featureRepository,
                            SprintRepository sprintRepository,
                            CodeGenerator codeGenerator, UserService userService,
                            IdGenerator idGenerator) {
        this.userStoryRepository = userStoryRepository;
        this.acRepository = acRepository;
        this.featureRepository = featureRepository;
        this.sprintRepository = sprintRepository;
        this.codeGenerator = codeGenerator;
        this.userService = userService;
        this.idGenerator = idGenerator;
    }

    @Transactional
    public UserStory create(Long requirementId, String requirementCode, Long featureId,
                            String title, String description, SourceEnum source) {
        UserStory s = new UserStory();
        s.setId(idGenerator.nextId());
        s.setCode(codeGenerator.nextStoryCode(requirementCode));
        s.setRequirementId(requirementId);
        s.setFeatureId(featureId);
        s.setTitle(title);
        s.setDescription(description);
        s.setSource(source);
        s.setCreatedAt(Instant.now());
        s.setUpdatedAt(Instant.now());
        return userStoryRepository.save(s);
    }

    /** 编辑故事（故事点/任务模板 ID/牵头人/标题/描述/优先级/所属特性）。 */
    @Transactional
    public UserStory update(Long id, String title, String description, Integer storyPoint,
                            Integer taskTemplateId, Integer priority, Long leader, Long featureId) {
        UserStory s = getOrThrow(id);
        if (taskTemplateId != null && !TaskTemplateEnum.isValid(taskTemplateId)) {
            throw new BusinessException(400, "非法任务模板 ID：" + taskTemplateId
                    + "（枚举：0/2997240/3008364/3008363）");
        }
        if (title != null) s.setTitle(title);
        if (description != null) s.setDescription(description);
        if (storyPoint != null) {
            s.setStoryPoint(storyPoint);
            s.setStoryPointSource("MANUAL_ADJUSTED");
        }
        if (taskTemplateId != null) s.setTaskTemplateId(taskTemplateId);
        if (priority != null) s.setPriority(priority);
        if (leader != null) s.setLeader(leader);
        if (featureId != null) s.setFeatureId(featureId);
        s.setSource(SourceEnum.MANUAL_EDITED);
        s.setUpdatedAt(Instant.now());
        return userStoryRepository.save(s);
    }

    @Transactional
    public void delete(Long id) {
        UserStory s = getOrThrow(id);
        acRepository.deleteByUserStoryId(id);
        userStoryRepository.delete(s);
    }

    public UserStory getOrThrow(Long id) {
        return userStoryRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("用户故事不存在: " + id));
    }

    /** 故事状态规则：所有 AC 均已澄清 → 已澄清确认。 */
    public boolean isAllAcClarified(Long storyId) {
        long total = acRepository.countByUserStoryId(storyId);
        if (total == 0) {
            return false;
        }
        return acRepository.countByUserStoryIdAndStatus(storyId, AcStatus.CLARIFIED) == total;
    }

    /** 牵头人三级回退：故事牵头人 → 特性牵头人 → 「未指派」。 */
    public String resolveLeaderName(UserStory story) {
        String name = userService.nameOf(story.getLeader());
        if (name != null) {
            return name;
        }
        if (story.getFeatureId() != null) {
            Long featureLeader = featureRepository.findById(story.getFeatureId())
                    .map(f -> f.getLeader()).orElse(null);
            name = userService.nameOf(featureLeader);
            if (name != null) {
                return name;
            }
        }
        return "未指派";
    }

    public Map<String, Object> toVO(UserStory s) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", s.getId());
        vo.put("code", s.getCode());
        vo.put("requirementId", s.getRequirementId());
        vo.put("featureId", s.getFeatureId());
        vo.put("featureName", s.getFeatureId() == null ? null
                : featureRepository.findById(s.getFeatureId()).map(f -> f.getName()).orElse(null));
        vo.put("sprintId", s.getSprintId());
        vo.put("sprintName", s.getSprintId() == null ? null
                : sprintRepository.findById(s.getSprintId()).map(sp -> sp.getName()).orElse(null));
        vo.put("title", s.getTitle());
        vo.put("description", s.getDescription());
        vo.put("storyPoint", s.getStoryPoint());
        vo.put("storyPointSource", s.getStoryPointSource());
        vo.put("taskTemplateId", s.getTaskTemplateId());
        vo.put("priority", s.getPriority());
        vo.put("leaderId", s.getLeader());
        vo.put("leaderName", userService.nameOf(s.getLeader()));
        vo.put("assigneeName", resolveLeaderName(s));
        vo.put("source", s.getSource());
        long total = acRepository.countByUserStoryId(s.getId());
        long clarified = acRepository.countByUserStoryIdAndStatus(s.getId(), AcStatus.CLARIFIED);
        vo.put("acTotal", total);
        vo.put("acClarified", clarified);
        vo.put("clarifyStatus", total > 0 && clarified == total ? "已澄清确认" : "未澄清确认");
        vo.put("updatedAt", s.getUpdatedAt());
        return vo;
    }
}
