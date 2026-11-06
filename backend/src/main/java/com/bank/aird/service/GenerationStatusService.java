package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.entity.User;
import com.bank.aird.enums.GenerationState;
import com.bank.aird.enums.GenerationTrigger;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageApprovalRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 生成状态查询服务（P0-2 读侧）：前端轮询的唯一数据源 + 失败重试入口。
 */
@Service
public class GenerationStatusService {

    private final GenerationTaskRepository generationTaskRepository;
    private final RequirementRepository requirementRepository;
    private final StageApprovalRepository stageApprovalRepository;
    private final StageRolePolicy stageRolePolicy;
    private final RbacService rbacService;
    private final StateMachineService stateMachine;
    private final GenerationDispatcher generationDispatcher;
    private final IdGenerator idGenerator;

    @Value("${app.generation.poll-hint-ms:1500}")
    private long pollHintMs = 1500L;

    public GenerationStatusService(GenerationTaskRepository generationTaskRepository,
                                   RequirementRepository requirementRepository,
                                   StageApprovalRepository stageApprovalRepository,
                                   StageRolePolicy stageRolePolicy,
                                   RbacService rbacService,
                                   StateMachineService stateMachine,
                                   GenerationDispatcher generationDispatcher,
                                   IdGenerator idGenerator) {
        this.generationTaskRepository = generationTaskRepository;
        this.requirementRepository = requirementRepository;
        this.stageApprovalRepository = stageApprovalRepository;
        this.stageRolePolicy = stageRolePolicy;
        this.rbacService = rbacService;
        this.stateMachine = stateMachine;
        this.generationDispatcher = generationDispatcher;
        this.idGenerator = idGenerator;
    }

    /**
     * 生成状态（供前端按 {@code pollAfterMs} 轮询）。
     *
     * @param stage 可空；为空时返回该需求最近一条任务
     */
    public Map<String, Object> statusOf(Long requirementId, String stage) {
        Requirement requirement = requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        GenerationTask task;
        if (stage == null || stage.isBlank()) {
            task = generationTaskRepository.findTopByRequirementIdOrderByCreatedAtDesc(requirementId).orElse(null);
        } else {
            MergedStageEnum stageEnum = StageKeys.toEnum(stage);
            task = generationTaskRepository
                    .findTopByRequirementIdAndStageOrderByCreatedAtDesc(requirementId, stageEnum).orElse(null);
        }
        boolean running = task != null && !task.isFinished();
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("requirementId", requirementId);
        vo.put("status", requirement.getStatus());
        vo.put("statusLabel", requirement.getStatus().getLabel());
        vo.put("running", running);
        vo.put("task", task == null ? null : taskVO(task));
        vo.put("pollAfterMs", pollHintMs);
        vo.put("dispatchMode", generationDispatcher.mode());
        return vo;
    }

    private Map<String, Object> taskVO(GenerationTask task) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", task.getId());
        m.put("stage", task.getStage());
        m.put("stageLabel", task.getStage() == null ? null : task.getStage().getLabel());
        m.put("triggerType", task.getTriggerType());
        m.put("state", task.getState());
        m.put("reason", task.getReasonText());
        m.put("revisionNote", task.getRevisionNote());
        m.put("versionFrom", task.getVersionFrom());
        m.put("versionTo", task.getVersionTo());
        m.put("startedAt", task.getStartedAt());
        m.put("finishedAt", task.getFinishedAt());
        m.put("errorMessage", task.getErrorMessage());
        m.put("progressText", progressText(task));
        return m;
    }

    /** 进度文案（不硬编码在前端）。 */
    private String progressText(GenerationTask task) {
        if (task.getState() == GenerationState.FAILED) {
            return "生成失败：" + (task.getErrorMessage() == null ? "未知原因" : task.getErrorMessage());
        }
        if (task.getState() == GenerationState.SUCCESS) {
            return "已生成第 " + (task.getVersionTo() == null ? "-" : task.getVersionTo()) + " 版";
        }
        long elapsedSeconds = task.getStartedAt() == null ? 0L
                : Math.max(0L, Duration.between(task.getStartedAt(), Instant.now()).getSeconds());
        String action = switch (task.getStage()) {
            case SPEC_REVIEW -> "正在按打回意见重写需规";
            case FEATURE_STORY -> "正在按打回意见重生成特性与用户故事";
            case TEST_REPORT -> "正在退回⑤重跑并重出测试报告";
            default -> "正在生成";
        };
        String version = task.getVersionFrom() == null ? "" : " v" + (task.getVersionFrom() + 1);
        if (task.getState() == GenerationState.PENDING) {
            return action + version + "（排队中）";
        }
        return action + version + "（已运行 " + elapsedSeconds + "s）";
    }

    /**
     * 失败重试：生成<b>新</b>任务（不复用旧任务），沿用原打回原因与打回记录。
     */
    @Transactional
    public Map<String, Object> retry(Long requirementId, Long taskId, User operator) {
        Requirement requirement = requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        GenerationTask origin = generationTaskRepository.findById(taskId)
                .orElseThrow(() -> BusinessException.notFound("生成任务不存在: " + taskId));
        if (!requirementId.equals(origin.getRequirementId())) {
            throw BusinessException.notFound("生成任务 " + taskId + " 不属于需求 " + requirementId);
        }
        if (!stageRolePolicy.canConfirm(origin.getStage(), rbacService.roleCodesOf(operator.getId()))) {
            throw BusinessException.forbidden("当前角色无权重试该阶段的生成任务");
        }
        if (origin.getState() != GenerationState.FAILED) {
            throw BusinessException.conflict("该生成任务状态为「" + origin.getState().getLabel()
                    + "」，只有失败任务可重试");
        }
        List<GenerationTask> inFlight = generationTaskRepository.findByRequirementIdAndStateIn(requirementId,
                Set.of(GenerationState.PENDING, GenerationState.RUNNING));
        boolean stageBusy = inFlight.stream().anyMatch(t -> t.getStage() == origin.getStage());
        if (stageBusy) {
            throw BusinessException.conflict("该阶段已有进行中的生成任务，请等待其完成");
        }

        GenerationTask task = new GenerationTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(requirementId);
        task.setStage(origin.getStage());
        task.setTriggerType(GenerationTrigger.MANUAL_RETRY);
        task.setState(GenerationState.PENDING);
        task.setRejectRecordId(origin.getRejectRecordId());
        task.setReasonText(origin.getReasonText());
        task.setVersionFrom(origin.getVersionFrom());
        task.setPayloadJson(origin.getPayloadJson());
        task.setCreatedBy(operator.getId());
        task.setCreatedAt(Instant.now());
        generationTaskRepository.save(task);

        ensureGeneratingStatus(requirement, origin.getStage());

        int rejectSeq = 0;
        if (origin.getRejectRecordId() != null) {
            StageApproval approval = stageApprovalRepository.findById(origin.getRejectRecordId()).orElse(null);
            if (approval != null && approval.getRejectSeq() != null) {
                rejectSeq = approval.getRejectSeq();
            }
        }
        List<Long> retestStoryIds = extractStoryIds(origin.getPayloadJson());
        GenerationContext ctx = new GenerationContext(requirementId, origin.getStage(), task.getId(),
                origin.getReasonText(), rejectSeq, origin.getVersionFrom(), retestStoryIds);
        generationDispatcher.dispatch(task.getId(), ctx);

        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("generationTaskId", task.getId());
        vo.put("state", task.getState());
        vo.put("stage", task.getStage());
        vo.put("requirementStatus", requirement.getStatus());
        return vo;
    }

    /** 需求若已回到待确认（例如失败后人工改回），重试时先置回「生成中」。 */
    private void ensureGeneratingStatus(Requirement requirement, MergedStageEnum stage) {
        RequirementStatus current = requirement.getStatus();
        RequirementStatus target = switch (stage) {
            case SPEC_REVIEW -> RequirementStatus.SPEC_GENERATING;
            case FEATURE_STORY -> RequirementStatus.FEATURE_STORY_GENERATING;
            case TEST_REPORT -> RequirementStatus.CODE_GEN_REVIEWING;
            default -> null;
        };
        if (target == null || current == target) {
            return;
        }
        if (stateMachine.canTransition(current, target)) {
            stateMachine.transition(requirement, target, null, "AI", "GENERATION_RETRY", "重试生成任务");
        }
    }

    /** 从 payload_json 中取回 retestStoryIds（重试需保持「只返工指定故事」）。 */
    @SuppressWarnings("unchecked")
    private List<Long> extractStoryIds(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return List.of();
        }
        try {
            Map<String, Object> payload = com.bank.aird.common.JsonUtil.fromJson(payloadJson, Map.class);
            Object raw = payload == null ? null : payload.get("retestStoryIds");
            if (!(raw instanceof List<?> list)) {
                return List.of();
            }
            return list.stream()
                    .filter(Number.class::isInstance)
                    .map(item -> ((Number) item).longValue())
                    .toList();
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    /** 是否存在进行中的生成（供列表/待办判定打回中）。 */
    public boolean isGenerating(Long requirementId) {
        return !generationTaskRepository.findByRequirementIdAndStateIn(requirementId,
                Set.of(GenerationState.PENDING, GenerationState.RUNNING)).isEmpty();
    }
}
