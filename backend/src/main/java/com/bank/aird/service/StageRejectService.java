package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.EscalationLevel;
import com.bank.aird.enums.GenerationTrigger;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RejectTarget;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.RoleEnum;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.SpecDocumentRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.TestReportRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 打回核心服务（P0-1 / P0-2 / P1-1 / P1-3 / P1-4）。
 *
 * <p><b>一条打回 = 一条可追溯的返工指令</b>（去向 + 原因 + 次数 + 升级），落地顺序严格为：
 * 校验 → 留痕({@code stage_approval(REJECT)}) → 建 {@code generation_task(PENDING)} →
 * 改状态 → 最后 dispatch（附录 A 第 7 条：任何一步失败整体回滚，不留「打了回但没任务」的半成品）。</p>
 *
 * <p><b>去向矩阵（§3.1）</b>：</p>
 * <pre>
 * REQ_REVIEW    : REGENERATE / MANUAL_EDIT                → SUPPLEMENTING（人工补材料，不生成）
 * SPEC_REVIEW   : REGENERATE → SPEC_GENERATING（异步版本+1）
 *                 BACK_TO_PREV → SUPPLEMENTING（退回 ①）
 *                 MANUAL_EDIT → 原地 SPEC_PENDING_REVIEW
 * FEATURE_STORY : REGENERATE → FEATURE_STORY_GENERATING（版本化重生成）
 *                 BACK_TO_PREV → SPEC_PENDING_REVIEW（退回 ③）
 *                 MANUAL_EDIT → 原地
 * TEST_REPORT   : RETEST_ALL / RETEST_STORY → CODE_GEN_REVIEWING（退回 ⑤ 重跑，不再重写报告）
 * </pre>
 *
 * <p><b>连续打回阈值（P1-3）</b>：实时计算「自上次 APPROVE/ROLLBACK 以来的连续 REJECT 次数」，
 * 达 {@code app.stage-reject.max-rounds}（默认 3）后禁止 {@code REGENERATE}（409），
 * 但保留「转人工编辑 / 退回上一节点」人工出口。</p>
 */
@Service
public class StageRejectService {

    private static final Logger log = LoggerFactory.getLogger(StageRejectService.class);

    /** 卡点 → 卡点所需状态（与 StageConfirmService 完全一致，打回只在待确认时可用）。 */
    private static final Map<MergedStageEnum, RequirementStatus> GATE_STATUS = Map.of(
            MergedStageEnum.REQUIREMENT_REVIEW, RequirementStatus.PENDING_REVIEW,
            MergedStageEnum.SPEC_REVIEW, RequirementStatus.SPEC_PENDING_REVIEW,
            MergedStageEnum.FEATURE_STORY, RequirementStatus.FEATURE_STORY_PENDING_CONFIRM,
            MergedStageEnum.TEST_REPORT, RequirementStatus.REPORT_PENDING_CONFIRM);

    private final RequirementRepository requirementRepository;
    private final StateMachineService stateMachine;
    private final StageRolePolicy stageRolePolicy;
    private final StageApprovalRepository stageApprovalRepository;
    private final GenerationTaskRepository generationTaskRepository;
    private final GenerationDispatcher generationDispatcher;
    private final UserStoryRepository userStoryRepository;
    private final SpecDocumentRepository specDocumentRepository;
    private final TestReportRepository testReportRepository;
    private final RbacService rbacService;
    private final AuditLogService auditLogService;
    private final IdGenerator idGenerator;

    @Value("${app.stage-reject.max-rounds:3}")
    private int maxRounds = 3;

    public StageRejectService(RequirementRepository requirementRepository,
                              StateMachineService stateMachine,
                              StageRolePolicy stageRolePolicy,
                              StageApprovalRepository stageApprovalRepository,
                              GenerationTaskRepository generationTaskRepository,
                              GenerationDispatcher generationDispatcher,
                              UserStoryRepository userStoryRepository,
                              SpecDocumentRepository specDocumentRepository,
                              TestReportRepository testReportRepository,
                              RbacService rbacService,
                              AuditLogService auditLogService,
                              IdGenerator idGenerator) {
        this.requirementRepository = requirementRepository;
        this.stateMachine = stateMachine;
        this.stageRolePolicy = stageRolePolicy;
        this.stageApprovalRepository = stageApprovalRepository;
        this.generationTaskRepository = generationTaskRepository;
        this.generationDispatcher = generationDispatcher;
        this.userStoryRepository = userStoryRepository;
        this.specDocumentRepository = specDocumentRepository;
        this.testReportRepository = testReportRepository;
        this.rbacService = rbacService;
        this.auditLogService = auditLogService;
        this.idGenerator = idGenerator;
    }

    /** 打回结果（供 Controller 组装 §3.1 出参）。 */
    public record RejectResult(Requirement requirement, StageApproval record, GenerationTask task,
                               int rejectSeq, EscalationLevel escalationLevel,
                               List<String> redoOwnerRoles, String statusLabel) {
    }

    /** 兼容重载（4 参）：等价于「去向缺省」。 */
    @Transactional
    public Requirement reject(Long requirementId, String stageKey, User operator, String reason) {
        return reject(requirementId, stageKey, operator, reason, null, null, null);
    }

    /** 兼容重载（7 参，系统设计 class-diagram 签名）：返回需求实体。 */
    @Transactional
    public Requirement reject(Long requirementId, String stageKey, User operator, String reason,
                              RejectTarget target, String targetStage, List<Long> retestStoryIds) {
        return rejectDetailed(requirementId, stageKey, operator, reason, target, targetStage, retestStoryIds)
                .requirement();
    }

    /**
     * 打回主入口（返回结构化结果，供接口回显 rejectSeq / generationTaskId / 升级级别）。
     */
    @Transactional
    public RejectResult rejectDetailed(Long requirementId, String stageKey, User operator, String reason,
                                       RejectTarget target, String targetStage, List<Long> retestStoryIds) {
        // ---------- 1. 校验（失败必须立刻 4xx，不能静默丢） ----------
        if (reason == null || reason.isBlank()) {
            throw new BusinessException(400, "打回原因必填");
        }
        MergedStageEnum stage = parseStage(stageKey);
        Requirement requirement = requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        Set<String> roleCodes = rbacService.roleCodesOf(operator.getId());
        if (!stageRolePolicy.canConfirm(stage, roleCodes)) {
            throw BusinessException.forbidden("当前角色无权打回该阶段");
        }
        RequirementStatus expected = GATE_STATUS.get(stage);
        if (requirement.getStatus() != expected) {
            throw BusinessException.conflict("当前阶段状态为「" + requirement.getStatus().getLabel()
                    + "」，不可打回（需「" + expected.getLabel() + "」）");
        }
        RejectTarget resolvedTarget = resolveTarget(stage, target);
        assertTargetAllowed(stage, resolvedTarget);
        List<Long> retestIds = normalizeStoryIds(retestStoryIds);
        if (resolvedTarget.requiresStoryIds() && retestIds.isEmpty()) {
            throw new BusinessException(400, "指定故事返工必须提供 retestStoryIds");
        }
        if (!retestIds.isEmpty()) {
            assertStoriesBelongToRequirement(requirementId, retestIds);
        }
        String resolvedTargetStage = resolveTargetStage(stage, resolvedTarget, targetStage);

        // ---------- 2. 连续打回次数 + 阈值升级（实时计算，不存冗余计数） ----------
        int seq = consecutiveRejects(requirementId, stage.name()) + 1;
        if (resolvedTarget.limitedByThreshold() && seq > maxRounds) {
            throw BusinessException.conflict("该阶段已连续打回 " + (seq - 1) + " 次（上限 " + maxRounds
                    + "），请改用「转人工编辑」或「退回上一节点」");
        }
        EscalationLevel escalation = resolveEscalation(seq);

        // ---------- 3. 留痕（打回记录不能被生成失败回滚） ----------
        StageApproval record = writeRejectRecord(requirement, stage, operator, reason, resolvedTarget,
                resolvedTargetStage, seq, escalation);

        // ---------- 4. 建生成任务（PENDING，与打回同生共死） ----------
        boolean needGeneration = stage != MergedStageEnum.REQUIREMENT_REVIEW && resolvedTarget.triggersGeneration();
        GenerationTask task = null;
        if (needGeneration) {
            task = createGenerationTask(requirement, stage, record, reason, resolvedTarget, retestIds);
            record.setGenerationTaskId(task.getId());
            stageApprovalRepository.save(record);
        }

        // ---------- 5. 状态置位（前端下一次轮询即拿到「生成中」） ----------
        applyStatusTransition(requirement, stage, resolvedTarget, operator, reason, resolvedTargetStage);

        // ---------- 6. 派发（ASYNC: afterCommit；SYNC: 内联） ----------
        if (task != null) {
            GenerationContext ctx = new GenerationContext(requirementId, stage, task.getId(), reason, seq,
                    task.getVersionFrom(), retestIds);
            generationDispatcher.dispatch(task.getId(), ctx);
        }

        List<String> redoRoles = redoRoles(stage, resolvedTarget, resolvedTargetStage);
        log.info("[stage-reject] req={} stage={} target={} seq={} escalation={} task={} status={}",
                requirementId, stage, resolvedTarget, seq, escalation,
                task == null ? null : task.getId(), requirement.getStatus());
        return new RejectResult(requirement, record, task, seq, escalation, redoRoles,
                requirement.getStatus().getLabel());
    }

    // ---------- 校验辅助 ----------

    private MergedStageEnum parseStage(String stageKey) {
        if (stageKey == null) {
            throw new BusinessException(400, "非法确认阶段: null");
        }
        return switch (stageKey) {
            case "REQ_REVIEW" -> MergedStageEnum.REQUIREMENT_REVIEW;
            case "SPEC_REVIEW" -> MergedStageEnum.SPEC_REVIEW;
            case "FEATURE_STORY" -> MergedStageEnum.FEATURE_STORY;
            case "TEST_REPORT" -> MergedStageEnum.TEST_REPORT;
            default -> throw new BusinessException(400, "非法确认阶段: " + stageKey
                    + "（合法值：REQ_REVIEW/SPEC_REVIEW/FEATURE_STORY/TEST_REPORT）");
        };
    }

    private RejectTarget resolveTarget(MergedStageEnum stage, RejectTarget target) {
        if (target != null) {
            return target;
        }
        RejectTarget def = RejectTarget.defaultOf(stage);
        if (def == null) {
            throw new BusinessException(400, "阶段「" + stage.getLabel() + "」不支持打回");
        }
        return def;
    }

    private void assertTargetAllowed(MergedStageEnum stage, RejectTarget target) {
        if (!RejectTarget.allowedOf(stage).contains(target)) {
            String allowed = RejectTarget.allowedOf(stage).stream()
                    .map(Enum::name).collect(Collectors.joining("/"));
            throw new BusinessException(400, "阶段「" + stage.getLabel() + "」不支持去向「" + target.name()
                    + "」（合法：" + allowed + "）");
        }
    }

    private List<Long> normalizeStoryIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Long> cleaned = new ArrayList<>();
        for (Long id : ids) {
            if (id != null && !cleaned.contains(id)) {
                cleaned.add(id);
            }
        }
        return cleaned;
    }

    private void assertStoriesBelongToRequirement(Long requirementId, List<Long> storyIds) {
        List<UserStory> stories = userStoryRepository.findByRequirementId(requirementId);
        Set<Long> owned = stories.stream().map(UserStory::getId).collect(Collectors.toSet());
        List<Long> invalid = storyIds.stream().filter(id -> !owned.contains(id)).toList();
        if (!invalid.isEmpty()) {
            throw new BusinessException(400, "指定故事不属于该需求（或已不是当前版）：" + invalid);
        }
    }

    /** 显式 targetStage 优先；否则按去向推导（用于前端展示「退回到哪一步」）。 */
    private String resolveTargetStage(MergedStageEnum stage, RejectTarget target, String explicit) {
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim();
        }
        return switch (target) {
            case BACK_TO_PREV -> stage == MergedStageEnum.FEATURE_STORY
                    ? MergedStageEnum.SPEC_REVIEW.name()
                    : MergedStageEnum.REQUIREMENT_REVIEW.name();
            case RETEST_ALL, RETEST_STORY -> MergedStageEnum.CODE_GEN_REVIEW.name();
            default -> stage.name();
        };
    }

    /**
     * 「自上次通过以来的连续打回次数」：按时间升序扫描，遇到 APPROVE / ROLLBACK 即清零重算。
     */
    public int consecutiveRejects(Long requirementId, String stage) {
        int count = 0;
        for (StageApproval approval : stageApprovalRepository
                .findByRequirementIdAndStageOrderByOperateTimeAsc(requirementId, stage)) {
            if (approval.getAction() == StageAction.APPROVE || approval.getAction() == StageAction.ROLLBACK) {
                count = 0;
            } else if (approval.getAction() == StageAction.REJECT) {
                count++;
            }
        }
        return count;
    }

    /**
     * 升级级别：第 2 次起 WARN；超过上限（即"第 N+1 次"）→ FORCED_MANUAL（此时 REGENERATE 已被 409 拒绝，
     * 只剩人工出口）。
     */
    public EscalationLevel resolveEscalation(int rejectSeq) {
        if (rejectSeq > maxRounds) {
            return EscalationLevel.FORCED_MANUAL;
        }
        if (rejectSeq >= 2) {
            return EscalationLevel.WARN;
        }
        return EscalationLevel.NONE;
    }

    // ---------- 写侧 ----------

    private StageApproval writeRejectRecord(Requirement requirement, MergedStageEnum stage, User operator,
                                            String reason, RejectTarget target, String targetStage,
                                            int seq, EscalationLevel escalation) {
        StageApproval approval = new StageApproval();
        approval.setId(idGenerator.nextId());
        approval.setRequirementId(requirement.getId());
        approval.setStage(stage.name());
        approval.setAction(StageAction.REJECT);
        approval.setOperatorId(operator.getId());
        approval.setOperatorName(operator.getName());
        approval.setOperatorRole(operator.getRole());
        approval.setOperateTime(Instant.now());
        approval.setComment(reason);
        approval.setRejectTarget(target);
        approval.setTargetStage(targetStage);
        approval.setRejectSeq(seq);
        approval.setEscalationLevel(escalation);
        approval.setRespondedAt(null);
        return stageApprovalRepository.save(approval);
    }

    private GenerationTask createGenerationTask(Requirement requirement, MergedStageEnum stage,
                                                StageApproval record, String reason, RejectTarget target,
                                                List<Long> retestStoryIds) {
        GenerationTask task = new GenerationTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(requirement.getId());
        task.setStage(stage);
        task.setTriggerType(target == RejectTarget.REGENERATE
                ? GenerationTrigger.REJECT_REGENERATE : GenerationTrigger.REJECT_RETEST);
        task.setState(com.bank.aird.enums.GenerationState.PENDING);
        task.setRejectRecordId(record.getId());
        task.setReasonText(reason);
        task.setVersionFrom(versionFrom(stage, requirement.getId()));
        task.setPayloadJson(JsonUtil.toJson(Map.of(
                "rejectTarget", target.name(),
                "targetStage", record.getTargetStage() == null ? "" : record.getTargetStage(),
                "retestStoryIds", retestStoryIds)));
        task.setCreatedBy(record.getOperatorId());
        task.setCreatedAt(Instant.now());
        return generationTaskRepository.save(task);
    }

    /** 生成前版本快照（③ 取需规版本，④ 取 story/feature 最大版本，⑧ 取报告版本）。 */
    private Integer versionFrom(MergedStageEnum stage, Long requirementId) {
        return switch (stage) {
            case SPEC_REVIEW -> specDocumentRepository.findTopByRequirementIdOrderByVersionDesc(requirementId)
                    .map(com.bank.aird.entity.SpecDocument::getVersion).orElse(0);
            case FEATURE_STORY -> userStoryRepository.findByRequirementId(requirementId).stream()
                    .map(s -> s.getVersion() == null ? 1 : s.getVersion())
                    .max(Integer::compareTo).orElse(0);
            case TEST_REPORT -> testReportRepository.findTopByRequirementIdOrderByVersionDesc(requirementId)
                    .map(com.bank.aird.entity.TestReport::getVersion).orElse(0);
            default -> 0;
        };
    }

    /**
     * 状态置位（唯一入口 {@link StateMachineService#transition}，禁止直接 setStatus）。
     *
     * <p>{@code MANUAL_EDIT} 不改状态（原地复核），因此以审计日志留痕动作名
     * {@code STAGE_REJECT_MANUAL_EDIT}（附录 A 第 5 条要求动作名可辨识）。</p>
     */
    private void applyStatusTransition(Requirement requirement, MergedStageEnum stage, RejectTarget target,
                                       User operator, String reason, String targetStage) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("stage", stage.name());
        detail.put("rejectTarget", target.name());
        detail.put("targetStage", targetStage);
        detail.put("reason", reason);
        switch (stage) {
            case REQUIREMENT_REVIEW -> stateMachine.transition(requirement, RequirementStatus.SUPPLEMENTING,
                    operator.getId(), operator.getName(), "STAGE_REJECT_BACK_TO_PREV", detail);
            case SPEC_REVIEW -> {
                switch (target) {
                    case BACK_TO_PREV -> stateMachine.transition(requirement, RequirementStatus.SUPPLEMENTING,
                            operator.getId(), operator.getName(), "STAGE_REJECT_BACK_TO_PREV", detail);
                    case MANUAL_EDIT -> auditManualEdit(requirement, operator, detail);
                    default -> stateMachine.transition(requirement, RequirementStatus.SPEC_GENERATING,
                            operator.getId(), operator.getName(), "STAGE_REJECT_REGENERATE", detail);
                }
            }
            case FEATURE_STORY -> {
                switch (target) {
                    case BACK_TO_PREV -> stateMachine.transition(requirement, RequirementStatus.SPEC_PENDING_REVIEW,
                            operator.getId(), operator.getName(), "STAGE_REJECT_BACK_TO_PREV", detail);
                    case MANUAL_EDIT -> auditManualEdit(requirement, operator, detail);
                    default -> stateMachine.transition(requirement, RequirementStatus.FEATURE_STORY_GENERATING,
                            operator.getId(), operator.getName(), "STAGE_REJECT_REGENERATE", detail);
                }
            }
            case TEST_REPORT -> stateMachine.transition(requirement, RequirementStatus.CODE_GEN_REVIEWING,
                    operator.getId(), operator.getName(), "STAGE_REJECT_RETEST", detail);
            default -> throw new BusinessException(400, "阶段「" + stage.getLabel() + "」不支持打回");
        }
    }

    /** 转人工编辑：状态原地不动，仅写审计（动作名可辨识，便于事后追责）。 */
    private void auditManualEdit(Requirement requirement, User operator, Map<String, Object> detail) {
        auditLogService.log(requirement.getId(), operator.getId(), operator.getName(),
                "STAGE_REJECT_MANUAL_EDIT", requirement.getStatus().name(), requirement.getStatus().name(), detail);
        requirement.setUpdatedAt(Instant.now());
        requirementRepository.save(requirement);
    }

    /**
     * 待办落给谁：退回上一节点时落给「目标阶段」的重做方（例如 ③ → ① 落给业务提出人），
     * 其余落给当前阶段的重做方。
     */
    private List<String> redoRoles(MergedStageEnum stage, RejectTarget target, String targetStage) {
        MergedStageEnum ownerStage = stage;
        if (target == RejectTarget.BACK_TO_PREV && targetStage != null) {
            for (MergedStageEnum candidate : MergedStageEnum.values()) {
                if (candidate.name().equals(targetStage)) {
                    ownerStage = candidate;
                    break;
                }
            }
        }
        List<String> roles = new ArrayList<>();
        for (RoleEnum role : stageRolePolicy.redoOwnerRoles(ownerStage)) {
            roles.add(role.name());
        }
        return roles;
    }
}
