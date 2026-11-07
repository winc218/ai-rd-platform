package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.Feature;
import com.bank.aird.entity.FeaturePhaseRecord;
import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.GenerationState;
import com.bank.aird.enums.GenerationTrigger;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.RoleEnum;
import com.bank.aird.enums.SubmitTestStatus;
import com.bank.aird.enums.UatStatus;
import com.bank.aird.repository.FeaturePhaseRecordRepository;
import com.bank.aird.repository.FeatureRepository;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.repo.RepoScopeResolver;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 提测管理服务（特性级 12/13 阶段）：列表筛选 + 提测 + UAT 完成 + ⑫提测退回 + ⑬UAT 退回 + 需求级进度汇总。
 *
 * <p><b>退回语义（P1-5）</b>：</p>
 * <ul>
 *   <li>{@code STORY_REWORK}（默认）：只把特性置退回态（{@code SUBMIT_TEST_REJECTED} / {@code UAT_REJECTED}），
 *       需求状态保持不变（{@code COMPLETED}），返工待办按角色实时聚合给开发/需求管理员；</li>
 *   <li>{@code BACK_TO_SPEC_GEN}：额外把需求 {@code COMPLETED → CODE_GEN_REVIEWING} 并建
 *       {@code generation_task(trigger=REJECT_RETEST)} 异步重跑 ⑤⑥⑦→⑧（先过投产守卫）。</li>
 * </ul>
 *
 * <p><b>门禁无需改动</b>：{@code PhaseGateService} 只在 {@code SUBMITTED} 时拒绝重复提测，
 * 因此 {@code SUBMIT_TEST_REJECTED} 可直接再次提测；UAT 退回只改 {@code uatStatus}、
 * 不动 {@code submitTestStatus}，因此可直接再次标记 UAT 完成。</p>
 */
@Service
public class SubmitTestService {

    /** 退回去向：只让故事返工（默认）。 */
    public static final String REJECT_TO_STORY_REWORK = "STORY_REWORK";
    /** 退回去向：退回开发重跑 ⑤（可选分支）。 */
    public static final String REJECT_TO_BACK_TO_SPEC_GEN = "BACK_TO_SPEC_GEN";

    private final FeatureRepository featureRepository;
    private final FeaturePhaseRecordRepository phaseRecordRepository;
    private final UserStoryRepository userStoryRepository;
    private final RequirementRepository requirementRepository;
    private final GenerationTaskRepository generationTaskRepository;
    private final PhaseGateService phaseGateService;
    private final StageRolePolicy stageRolePolicy;
    private final RbacService rbacService;
    private final AuditLogService auditLogService;
    private final ReleaseGuardService releaseGuardService;
    private final StateMachineService stateMachine;
    private final GenerationDispatcher generationDispatcher;
    private final IdGenerator idGenerator;
    private final RepoScopeResolver repoScopeResolver;

    public SubmitTestService(FeatureRepository featureRepository,
                             FeaturePhaseRecordRepository phaseRecordRepository,
                             UserStoryRepository userStoryRepository,
                             RequirementRepository requirementRepository,
                             GenerationTaskRepository generationTaskRepository,
                             PhaseGateService phaseGateService,
                             StageRolePolicy stageRolePolicy,
                             RbacService rbacService,
                             AuditLogService auditLogService,
                             ReleaseGuardService releaseGuardService,
                             StateMachineService stateMachine,
                             GenerationDispatcher generationDispatcher,
                             IdGenerator idGenerator,
                             RepoScopeResolver repoScopeResolver) {
        this.featureRepository = featureRepository;
        this.phaseRecordRepository = phaseRecordRepository;
        this.userStoryRepository = userStoryRepository;
        this.requirementRepository = requirementRepository;
        this.generationTaskRepository = generationTaskRepository;
        this.phaseGateService = phaseGateService;
        this.stageRolePolicy = stageRolePolicy;
        this.rbacService = rbacService;
        this.auditLogService = auditLogService;
        this.releaseGuardService = releaseGuardService;
        this.stateMachine = stateMachine;
        this.generationDispatcher = generationDispatcher;
        this.idGenerator = idGenerator;
        this.repoScopeResolver = repoScopeResolver;
    }

    /**
     * 按特性列出提测管理清单。
     *
     * @param status NOT_SUBMITTED / SUBMITTED / UAT_DONE / SUBMIT_TEST_REJECTED / UAT_REJECTED（可空=全部）
     */
    public List<Map<String, Object>> list(String status, Long requirementId, String keyword, Long operatorId) {
        List<FeaturePhaseRecord> records;
        if ("NOT_SUBMITTED".equals(status)) {
            records = phaseRecordRepository.findBySubmitTestStatus(SubmitTestStatus.NOT_SUBMITTED);
        } else if ("SUBMITTED".equals(status)) {
            records = phaseRecordRepository.findBySubmitTestStatusAndUatStatus(SubmitTestStatus.SUBMITTED, UatStatus.NOT_DONE);
        } else if ("UAT_DONE".equals(status)) {
            records = phaseRecordRepository.findByUatStatus(UatStatus.DONE);
        } else if ("SUBMIT_TEST_REJECTED".equals(status)) {
            records = phaseRecordRepository.findBySubmitTestStatus(SubmitTestStatus.SUBMIT_TEST_REJECTED);
        } else if ("UAT_REJECTED".equals(status)) {
            records = phaseRecordRepository.findByUatStatus(UatStatus.UAT_REJECTED);
        } else {
            records = phaseRecordRepository.findAll();
        }
        boolean canOperate = operatorId != null
                && stageRolePolicy.canOperateFeaturePhase(rbacService.roleCodesOf(operatorId));
        // 处方 4（9008 → ≤6）：先批量取特性，再批量取需求/故事，最后按行装配
        Map<Long, Feature> featureById = featureRepository.findAllById(
                        records.stream().map(FeaturePhaseRecord::getFeatureId).distinct().toList())
                .stream().collect(Collectors.toMap(Feature::getId, f -> f));
        // 先收集「特性 + 提测记录」对，按「最新在前」排序后再转 VO（避免新特性落在最后一页）
        List<FeaturePhaseRow> rows = new ArrayList<>();
        for (FeaturePhaseRecord rec : records) {
            if (requirementId != null && !requirementId.equals(rec.getRequirementId())) {
                continue;
            }
            Feature feature = featureById.get(rec.getFeatureId());
            if (feature == null) {
                continue;
            }
            // ④ 版本化后旧版特性（active=false）不进提测管理清单
            if (!feature.isActiveVersion()) {
                continue;
            }
            if (keyword != null && !keyword.isBlank()
                    && !feature.getCode().contains(keyword) && !feature.getName().contains(keyword)) {
                continue;
            }
            rows.add(new FeaturePhaseRow(feature, rec));
        }
        rows.sort((a, b) -> compareNewestFirst(a.feature(), b.feature()));
        List<Long> requirementIds = rows.stream()
                .map(row -> row.feature().getRequirementId()).filter(Objects::nonNull).distinct().toList();
        Map<Long, Requirement> requirementById = requirementIds.isEmpty() ? Map.of()
                : requirementRepository.findAllById(requirementIds).stream()
                .collect(Collectors.toMap(Requirement::getId, r -> r));
        List<Long> featureIds = rows.stream().map(row -> row.feature().getId()).distinct().toList();
        Map<Long, List<UserStory>> storiesByFeature = featureIds.isEmpty() ? Map.of()
                : userStoryRepository.findByFeatureIdInAndActiveTrue(featureIds).stream()
                .collect(Collectors.groupingBy(UserStory::getFeatureId));
        List<Map<String, Object>> result = new ArrayList<>();
        for (FeaturePhaseRow row : rows) {
            result.add(toItemVO(row.feature(), row.record(), canOperate, requirementById, storiesByFeature));
        }
        return result;
    }

    /** 提测清单行（特性 + 提测记录），排序用中间结构。 */
    private record FeaturePhaseRow(Feature feature, FeaturePhaseRecord record) {
    }

    /**
     * 「最新在前」比较器：优先按特性 {@code updatedAt} 倒序，空值回落 {@code createdAt}，
     * 时间相同/都为空时按特性 id 倒序兜底，保证分页结果稳定（新特性落在第 1 页）。
     */
    private int compareNewestFirst(Feature a, Feature b) {
        Instant left = a.getUpdatedAt() != null ? a.getUpdatedAt() : a.getCreatedAt();
        Instant right = b.getUpdatedAt() != null ? b.getUpdatedAt() : b.getCreatedAt();
        int byTime;
        if (left != null && right != null) {
            byTime = right.compareTo(left);
        } else if (left != null) {
            byTime = -1;
        } else if (right != null) {
            byTime = 1;
        } else {
            byTime = 0;
        }
        if (byTime != 0) {
            return byTime;
        }
        long leftId = a.getId() == null ? 0L : a.getId();
        long rightId = b.getId() == null ? 0L : b.getId();
        return Long.compare(rightId, leftId);
    }

    /** 单条装配（提测/UAT 完成后的单特性响应）：内部只查本条，行为与改造前一致。 */
    private Map<String, Object> toItemVO(Feature feature, FeaturePhaseRecord rec, boolean canOperate) {
        Requirement requirement = feature.getRequirementId() == null ? null
                : requirementRepository.findById(feature.getRequirementId()).orElse(null);
        Map<Long, Requirement> requirementById = requirement == null
                ? Map.of() : Map.of(requirement.getId(), requirement);
        Map<Long, List<UserStory>> storiesByFeature = Map.of(feature.getId(),
                userStoryRepository.findByFeatureId(feature.getId()));
        return toItemVO(feature, rec, canOperate, requirementById, storiesByFeature);
    }

    /**
     * 提测清单行装配（处方 4）：需求/故事走批量预取的 Map，不再逐行查询。
     */
    private Map<String, Object> toItemVO(Feature feature, FeaturePhaseRecord rec, boolean canOperate,
                                         Map<Long, Requirement> requirementById,
                                         Map<Long, List<UserStory>> storiesByFeature) {
        Requirement requirement = feature.getRequirementId() == null
                ? null : requirementById.get(feature.getRequirementId());
        List<UserStory> stories = storiesByFeature.getOrDefault(feature.getId(), List.of());
        long passedCount = stories.stream()
                .filter(s -> requirement != null && requirement.getStatus() == RequirementStatus.COMPLETED)
                .count();
        boolean allPassed = !stories.isEmpty() && passedCount == stories.size();
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("featureId", feature.getId());
        vo.put("featureCode", feature.getCode());
        vo.put("featureName", feature.getName());
        vo.put("featureVersion", feature.getVersion());
        vo.put("leaderId", feature.getLeader());
        vo.put("requirementId", feature.getRequirementId());
        vo.put("requirementCode", requirement == null ? "-" : requirement.getCode());
        vo.put("requirementName", requirement == null ? "-" : requirement.getTitle());
        vo.put("totalStoryCount", stories.size());
        vo.put("passedStoryCount", passedCount);
        vo.put("storiesAll8Passed", allPassed);
        vo.put("submitTestStatus", rec.getSubmitTestStatus());
        vo.put("submitTestStatusLabel", rec.getSubmitTestStatus().getLabel());
        vo.put("submitTestTime", rec.getSubmitTestTime());
        vo.put("submitTestOperatorName", rec.getSubmitTestOperatorName());
        vo.put("uatStatus", rec.getUatStatus());
        vo.put("uatStatusLabel", rec.getUatStatus().getLabel());
        vo.put("uatCompleteTime", rec.getUatCompleteTime());
        vo.put("uatOperatorName", rec.getUatOperatorName());
        // ---------- ⑫⑬ 退回留痕 ----------
        vo.put("submitTestRejectTime", rec.getSubmitTestRejectTime());
        vo.put("submitTestRejectOperatorName", rec.getSubmitTestRejectOperatorName());
        vo.put("submitTestRejectReason", rec.getSubmitTestRejectReason());
        vo.put("submitTestRejectRound", rec.getSubmitTestRejectRound());
        vo.put("submitTestRejectStoryIds", parseStoryIds(rec.getSubmitTestRejectStoryIds()));
        vo.put("uatRejectTime", rec.getUatRejectTime());
        vo.put("uatRejectOperatorName", rec.getUatRejectOperatorName());
        vo.put("uatRejectReason", rec.getUatRejectReason());
        vo.put("uatRejectRound", rec.getUatRejectRound());
        vo.put("uatRejectStoryIds", parseStoryIds(rec.getUatRejectStoryIds()));

        // ---------- 前置校验置灰原因（退回态 → 可重新操作，文案与真实能力一致） ----------
        String submitDisabledReason = null;
        if (rec.getSubmitTestStatus() == SubmitTestStatus.SUBMITTED) {
            submitDisabledReason = "该特性已提测";
        } else if (!allPassed) {
            submitDisabledReason = "该特性下仍有用户故事未完成 8 阶段（" + passedCount + "/" + stories.size() + "）";
        }
        String submitHint = rec.getSubmitTestStatus() == SubmitTestStatus.SUBMIT_TEST_REJECTED
                ? "已提测退回（第 " + rec.getSubmitTestRejectRound() + " 次），可重新提测" : null;
        String uatDisabledReason = null;
        if (rec.getUatStatus() == UatStatus.DONE) {
            uatDisabledReason = "该特性 UAT 已完成";
        } else if (rec.getSubmitTestStatus() != SubmitTestStatus.SUBMITTED) {
            uatDisabledReason = "该特性尚未提测";
        }
        String uatHint = rec.getUatStatus() == UatStatus.UAT_REJECTED
                ? "UAT 不通过（第 " + rec.getUatRejectRound() + " 次），可重新标记完成" : null;

        vo.put("canSubmitTest", canOperate && submitDisabledReason == null);
        vo.put("submitDisabledReason", submitDisabledReason);
        vo.put("submitHint", submitHint);
        vo.put("canUatComplete", canOperate && uatDisabledReason == null);
        vo.put("uatDisabledReason", uatDisabledReason);
        vo.put("uatHint", uatHint);
        // 退回按钮可用性：已提测才可退回提测；已提测且未完成才可退回 UAT
        vo.put("canRejectSubmitTest", canOperate && rec.getSubmitTestStatus() == SubmitTestStatus.SUBMITTED);
        vo.put("canRejectUat", canOperate && rec.getSubmitTestStatus() == SubmitTestStatus.SUBMITTED
                && rec.getUatStatus() != UatStatus.DONE);
        return vo;
    }

    /** 提测（12 阶段）。重提时保留 {@code *_reject_round} 与历史原因（不覆盖历史）。 */
    @Transactional
    public Map<String, Object> submitTest(Long featureId, User operator, String remark) {
        phaseGateService.assertFeatureReadyForSubmitTest(featureId);
        if (!stageRolePolicy.canOperateFeaturePhase(rbacService.roleCodesOf(operator.getId()))) {
            throw BusinessException.forbidden("当前角色无权执行提测（需需求管理员/QA）");
        }
        Feature feature = featureRepository.findById(featureId).orElseThrow();
        FeaturePhaseRecord rec = phaseRecordRepository.findByFeatureId(featureId).orElseThrow();
        String fromStatus = rec.getSubmitTestStatus().name();
        rec.setSubmitTestStatus(SubmitTestStatus.SUBMITTED);
        rec.setSubmitTestTime(Instant.now());
        rec.setSubmitTestOperatorId(operator.getId());
        rec.setSubmitTestOperatorName(operator.getName());
        rec.setUpdatedAt(Instant.now());
        phaseRecordRepository.save(rec);
        auditLogService.log(rec.getRequirementId(), operator.getId(), operator.getName(),
                "SUBMIT_TEST", fromStatus, "SUBMITTED",
                Map.of("featureCode", feature.getCode(), "remark", remark == null ? "" : remark,
                        "rejectRound", String.valueOf(rec.getSubmitTestRejectRound()),
                        "historyRejectReason", rec.getSubmitTestRejectReason() == null
                                ? "" : rec.getSubmitTestRejectReason()));
        return toItemVO(feature, rec, true);
    }

    /** 标记 UAT 完成（13 阶段）。UAT 退回后可直接再次标记完成（门禁只要求已提测）。 */
    @Transactional
    public Map<String, Object> uatComplete(Long featureId, User operator, String remark) {
        phaseGateService.assertFeatureReadyForUatComplete(featureId);
        if (!stageRolePolicy.canOperateFeaturePhase(rbacService.roleCodesOf(operator.getId()))) {
            throw BusinessException.forbidden("当前角色无权标记 UAT 完成（需需求管理员/QA）");
        }
        Feature feature = featureRepository.findById(featureId).orElseThrow();
        FeaturePhaseRecord rec = phaseRecordRepository.findByFeatureId(featureId).orElseThrow();
        String fromStatus = rec.getUatStatus().name();
        rec.setUatStatus(UatStatus.DONE);
        rec.setUatCompleteTime(Instant.now());
        rec.setUatOperatorId(operator.getId());
        rec.setUatOperatorName(operator.getName());
        rec.setUpdatedAt(Instant.now());
        phaseRecordRepository.save(rec);
        auditLogService.log(rec.getRequirementId(), operator.getId(), operator.getName(),
                "UAT_COMPLETE", fromStatus, "DONE",
                Map.of("featureCode", feature.getCode(), "remark", remark == null ? "" : remark,
                        "rejectRound", String.valueOf(rec.getUatRejectRound()),
                        "historyRejectReason", rec.getUatRejectReason() == null
                                ? "" : rec.getUatRejectReason()));
        return toItemVO(feature, rec, true);
    }

    // ---------- ⑫ 提测退回 ----------

    /**
     * 提测退回（特性级主入口）。
     *
     * @param rejectTo  STORY_REWORK（默认）| BACK_TO_SPEC_GEN
     * @param storyIds  指定不合格故事（可空）
     */
    @Transactional
    public Map<String, Object> rejectSubmitTest(Long featureId, User operator, String reason,
                                                String rejectTo, List<Long> storyIds) {
        if (reason == null || reason.isBlank()) {
            throw new BusinessException(400, "退回原因必填");
        }
        Feature feature = requireFeature(featureId);
        assertFeaturePhaseRole(operator, "提测退回");
        FeaturePhaseRecord rec = phaseRecordRepository.findByFeatureId(featureId)
                .orElseThrow(() -> BusinessException.notFound("该特性无提测记录: " + featureId));
        if (rec.getSubmitTestStatus() != SubmitTestStatus.SUBMITTED) {
            throw BusinessException.conflict("当前提测状态为「" + rec.getSubmitTestStatus().getLabel()
                    + "」，不可退回（仅「已提测」可退回）");
        }
        String target = normalizeRejectTo(rejectTo);
        List<Long> validatedStories = validateStories(featureId, storyIds);

        rec.setSubmitTestRejectTime(Instant.now());
        rec.setSubmitTestRejectOperatorId(operator.getId());
        rec.setSubmitTestRejectOperatorName(operator.getName());
        rec.setSubmitTestRejectReason(reason);
        rec.setSubmitTestRejectRound((rec.getSubmitTestRejectRound() == null ? 0 : rec.getSubmitTestRejectRound()) + 1);
        rec.setSubmitTestRejectStoryIds(joinStoryIds(validatedStories));
        rec.setSubmitTestStatus(REJECT_TO_BACK_TO_SPEC_GEN.equals(target)
                ? SubmitTestStatus.NOT_SUBMITTED : SubmitTestStatus.SUBMIT_TEST_REJECTED);
        rec.setUpdatedAt(Instant.now());
        phaseRecordRepository.save(rec);
        auditLogService.log(rec.getRequirementId(), operator.getId(), operator.getName(),
                "SUBMIT_TEST_REJECT", "SUBMITTED", rec.getSubmitTestStatus().name(),
                Map.of("featureCode", feature.getCode(), "reason", reason, "rejectTo", target,
                        "storyIds", validatedStories));

        GenerationTask task = applyRequirementLevelReject(feature, reason, target, validatedStories);
        return rejectVO(feature, rec, target, validatedStories, task);
    }

    // ---------- ⑬ UAT 退回 ----------

    @Transactional
    public Map<String, Object> rejectUat(Long featureId, User operator, String reason,
                                         String rejectTo, List<Long> storyIds) {
        if (reason == null || reason.isBlank()) {
            throw new BusinessException(400, "退回原因必填");
        }
        Feature feature = requireFeature(featureId);
        assertFeaturePhaseRole(operator, "UAT 退回");
        FeaturePhaseRecord rec = phaseRecordRepository.findByFeatureId(featureId)
                .orElseThrow(() -> BusinessException.notFound("该特性无提测记录: " + featureId));
        if (rec.getSubmitTestStatus() == SubmitTestStatus.NOT_SUBMITTED) {
            throw BusinessException.conflict("该特性尚未提测，不可退回 UAT");
        }
        String target = normalizeRejectTo(rejectTo);
        List<Long> validatedStories = validateStories(featureId, storyIds);

        rec.setUatRejectTime(Instant.now());
        rec.setUatRejectOperatorId(operator.getId());
        rec.setUatRejectOperatorName(operator.getName());
        rec.setUatRejectReason(reason);
        rec.setUatRejectRound((rec.getUatRejectRound() == null ? 0 : rec.getUatRejectRound()) + 1);
        rec.setUatRejectStoryIds(joinStoryIds(validatedStories));
        rec.setUatStatus(UatStatus.UAT_REJECTED);
        if (REJECT_TO_BACK_TO_SPEC_GEN.equals(target)) {
            rec.setSubmitTestStatus(SubmitTestStatus.NOT_SUBMITTED);
        }
        rec.setUpdatedAt(Instant.now());
        phaseRecordRepository.save(rec);
        auditLogService.log(rec.getRequirementId(), operator.getId(), operator.getName(),
                "UAT_REJECT", rec.getUatStatus().name(), UatStatus.UAT_REJECTED.name(),
                Map.of("featureCode", feature.getCode(), "reason", reason, "rejectTo", target,
                        "storyIds", validatedStories));

        GenerationTask task = applyRequirementLevelReject(feature, reason, target, validatedStories);
        return rejectVO(feature, rec, target, validatedStories, task);
    }

    /** 故事视角发起退回（PM 指定契约：内部转父特性）。 */
    @Transactional
    public Map<String, Object> rejectSubmitTestByStory(Long storyId, User operator, String reason,
                                                       String rejectTo, List<Long> storyIds) {
        UserStory story = userStoryRepository.findById(storyId)
                .orElseThrow(() -> BusinessException.notFound("用户故事不存在: " + storyId));
        if (story.getFeatureId() == null) {
            throw new BusinessException(400, "该用户故事未关联特性，无法发起特性级退回");
        }
        return rejectSubmitTest(story.getFeatureId(), operator, reason, rejectTo,
                mergeStoryId(storyIds, storyId));
    }

    @Transactional
    public Map<String, Object> rejectUatByStory(Long storyId, User operator, String reason,
                                                String rejectTo, List<Long> storyIds) {
        UserStory story = userStoryRepository.findById(storyId)
                .orElseThrow(() -> BusinessException.notFound("用户故事不存在: " + storyId));
        if (story.getFeatureId() == null) {
            throw new BusinessException(400, "该用户故事未关联特性，无法发起特性级退回");
        }
        return rejectUat(story.getFeatureId(), operator, reason, rejectTo, mergeStoryId(storyIds, storyId));
    }

    /**
     * 需求级影响：{@code BACK_TO_SPEC_GEN} 时退回 ⑤ 重跑（先过投产守卫），
     * {@code STORY_REWORK} 时需求状态保持不变（只挂返工待办）。
     */
    private GenerationTask applyRequirementLevelReject(Feature feature, String reason, String target,
                                                       List<Long> storyIds) {
        if (!REJECT_TO_BACK_TO_SPEC_GEN.equals(target)) {
            return null;
        }
        Long requirementId = feature.getRequirementId();
        releaseGuardService.assertNotReleased(requirementId);
        Requirement requirement = requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        if (requirement.getStatus() != RequirementStatus.COMPLETED) {
            throw BusinessException.conflict("需求当前状态为「" + requirement.getStatus().getLabel()
                    + "」，只有「已完成」需求可退回开发重跑");
        }
        // ⑫⑬ 与 P0#3 同源：退回重跑同样进入 ⑤，必须过 ④ 门禁；放在建 generation_task 与
        // stateMachine.transition 之前（铁律 5）。被拒时事务回滚，需求仍为「已完成」。
        repoScopeResolver.assertRepoScopeConfirmed(requirementId, "退回开发重跑");
        GenerationTask task = new GenerationTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(requirementId);
        task.setStage(MergedStageEnum.TEST_REPORT);
        task.setTriggerType(GenerationTrigger.REJECT_RETEST);
        task.setState(GenerationState.PENDING);
        task.setReasonText(reason);
        task.setVersionFrom(0);
        task.setPayloadJson(JsonUtil.toJson(Map.of("rejectTo", target, "storyIds", storyIds)));
        task.setCreatedAt(Instant.now());
        generationTaskRepository.save(task);

        stateMachine.transition(requirement, RequirementStatus.CODE_GEN_REVIEWING, null, "AI",
                "FEATURE_PHASE_BACK_TO_SPEC", Map.of("generationTaskId", String.valueOf(task.getId()),
                        "reason", reason));

        GenerationContext ctx = new GenerationContext(requirementId, MergedStageEnum.TEST_REPORT,
                task.getId(), reason, 0, task.getVersionFrom(), storyIds);
        generationDispatcher.dispatch(task.getId(), ctx);
        return task;
    }

    /** 需求级提测进度汇总（只统计 active=true 的当前版特性）。 */
    public Map<String, Object> summaryOfRequirement(Long requirementId) {
        List<FeaturePhaseRecord> records = phaseRecordRepository.findByRequirementId(requirementId).stream()
                .filter(rec -> featureRepository.findById(rec.getFeatureId())
                        .map(Feature::isActiveVersion).orElse(false))
                .toList();
        long submitted = records.stream()
                .filter(r -> r.getSubmitTestStatus() == SubmitTestStatus.SUBMITTED).count();
        long rejected = records.stream()
                .filter(r -> r.getSubmitTestStatus() == SubmitTestStatus.SUBMIT_TEST_REJECTED).count();
        long uatDone = records.stream().filter(r -> r.getUatStatus() == UatStatus.DONE).count();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("totalFeatures", records.size());
        m.put("submittedFeatures", submitted);
        m.put("rejectedFeatures", rejected);
        m.put("uatDoneFeatures", uatDone);
        m.put("progressText", records.isEmpty() ? "暂无特性" : submitted + "/" + records.size() + " 特性已提测");
        return m;
    }

    // ---------- 内部辅助 ----------

    private Feature requireFeature(Long featureId) {
        return featureRepository.findById(featureId)
                .orElseThrow(() -> BusinessException.notFound("特性不存在: " + featureId));
    }

    private void assertFeaturePhaseRole(User operator, String action) {
        if (!stageRolePolicy.canOperateFeaturePhase(rbacService.roleCodesOf(operator.getId()))) {
            throw BusinessException.forbidden("当前角色无权执行" + action + "（需需求管理员/QA）");
        }
    }

    private String normalizeRejectTo(String rejectTo) {
        if (rejectTo == null || rejectTo.isBlank()) {
            return REJECT_TO_STORY_REWORK;
        }
        String value = rejectTo.trim().toUpperCase();
        if (!REJECT_TO_STORY_REWORK.equals(value) && !REJECT_TO_BACK_TO_SPEC_GEN.equals(value)) {
            throw new BusinessException(400, "非法退回去向: " + rejectTo
                    + "（合法值：STORY_REWORK / BACK_TO_SPEC_GEN）");
        }
        return value;
    }

    private List<Long> validateStories(Long featureId, List<Long> storyIds) {
        if (storyIds == null || storyIds.isEmpty()) {
            return List.of();
        }
        List<Long> cleaned = storyIds.stream().filter(Objects::nonNull).distinct().toList();
        List<UserStory> stories = userStoryRepository.findByFeatureId(featureId);
        Set<Long> owned = stories.stream().map(UserStory::getId).collect(Collectors.toSet());
        List<Long> invalid = cleaned.stream().filter(id -> !owned.contains(id)).toList();
        if (!invalid.isEmpty()) {
            throw new BusinessException(400, "指定故事不属于该特性（或已不是当前版）：" + invalid);
        }
        return cleaned;
    }

    private List<Long> mergeStoryId(List<Long> storyIds, Long storyId) {
        List<Long> merged = new ArrayList<>();
        if (storyIds != null) {
            merged.addAll(storyIds.stream().filter(Objects::nonNull).toList());
        }
        if (!merged.contains(storyId)) {
            merged.add(storyId);
        }
        return merged;
    }

    private String joinStoryIds(List<Long> storyIds) {
        if (storyIds == null || storyIds.isEmpty()) {
            return null;
        }
        String joined = storyIds.stream().map(String::valueOf).collect(Collectors.joining(","));
        return joined.length() > 512 ? joined.substring(0, 512) : joined;
    }

    private List<Long> parseStoryIds(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(text -> !text.isEmpty())
                .map(text -> {
                    try {
                        return Long.parseLong(text);
                    } catch (NumberFormatException ex) {
                        return null;
                    }
                })
                .filter(Objects::nonNull)
                .toList();
    }

    private Map<String, Object> rejectVO(Feature feature, FeaturePhaseRecord rec, String target,
                                         List<Long> storyIds, GenerationTask task) {
        Requirement requirement = requirementRepository.findById(feature.getRequirementId()).orElse(null);
        int submitRound = rec.getSubmitTestRejectRound() == null ? 0 : rec.getSubmitTestRejectRound();
        int uatRound = rec.getUatRejectRound() == null ? 0 : rec.getUatRejectRound();
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("featureId", feature.getId());
        vo.put("requirementId", feature.getRequirementId());
        vo.put("rejectTo", target);
        vo.put("submitTestStatus", rec.getSubmitTestStatus());
        vo.put("submitTestStatusLabel", rec.getSubmitTestStatus().getLabel());
        vo.put("uatStatus", rec.getUatStatus());
        vo.put("uatStatusLabel", rec.getUatStatus().getLabel());
        vo.put("rejectRound", Math.max(submitRound, uatRound));
        vo.put("storyIds", storyIds);
        vo.put("requirementStatus", requirement == null ? null : requirement.getStatus());
        vo.put("generationTaskId", task == null ? null : task.getId());
        vo.put("generationState", task == null ? null : task.getState());
        vo.put("todosCreatedForRoles", REJECT_TO_BACK_TO_SPEC_GEN.equals(target)
                ? stageRolePolicy.redoOwnerRoles(MergedStageEnum.TEST_REPORT).stream().map(RoleEnum::name).toList()
                : List.of(RoleEnum.DEVELOPER.name(), RoleEnum.REQ_MANAGER.name()));
        return vo;
    }
}
