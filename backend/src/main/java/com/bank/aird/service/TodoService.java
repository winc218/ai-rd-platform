package com.bank.aird.service;

import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Feature;
import com.bank.aird.entity.FeaturePhaseRecord;
import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.entity.StageBlockRecord;
import com.bank.aird.entity.User;
import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.enums.EscalationLevel;
import com.bank.aird.enums.GenerationState;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.StageAction;
import com.bank.aird.enums.SubmitTestStatus;
import com.bank.aird.enums.UatStatus;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.FeaturePhaseRecordRepository;
import com.bank.aird.repository.FeatureRepository;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.StageBlockRecordRepository;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 我的待办工作台：按当前登录角色<b>实时聚合</b>（不落待办表）。
 *
 * <p><b>P0-2 的待办重塑</b>：打回后待办不再回给打回人，而是落给「重做方」——</p>
 * <ul>
 *   <li>{@code STAGE_REWORK}：该需求该阶段存在进行中的生成任务，且当前角色 ∈
 *       {@link StageRolePolicy#redoOwnerRoles}；生成期间原本错挂的 {@code STAGE_CONFIRM}
 *       会因 {@code status.isWaitingConfirm()==false} 自动消失；</li>
 *   <li>{@code STAGE_ESCALATION}：连续打回达上限（{@code escalation_level=FORCED_MANUAL}）且尚未响应，
 *       提示改用人工编辑/退回上一节点；</li>
 *   <li>{@code FEATURE_PHASE_REWORK}：⑫⑬ 退回后特性处于 {@code SUBMIT_TEST_REJECTED / UAT_REJECTED}；</li>
 *   <li>{@code STAGE_CONFIRM} 文案按 {@code lastRejectTarget} 动态化：生成完成后是
 *       「已按第 N 次打回意见生成第 M 版，待你复核」，而不是笼统「待确认」。</li>
 * </ul>
 */
@Service
public class TodoService {

    private final RequirementRepository requirementRepository;
    private final StageBlockRecordRepository blockRecordRepository;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final StageApprovalRepository stageApprovalRepository;
    private final GenerationTaskRepository generationTaskRepository;
    private final FeaturePhaseRecordRepository phaseRecordRepository;
    private final FeatureRepository featureRepository;
    private final StageRolePolicy stageRolePolicy;
    private final RbacService rbacService;

    public TodoService(RequirementRepository requirementRepository,
                       StageBlockRecordRepository blockRecordRepository,
                       CodeGenTaskRepository codeGenTaskRepository,
                       StageApprovalRepository stageApprovalRepository,
                       GenerationTaskRepository generationTaskRepository,
                       FeaturePhaseRecordRepository phaseRecordRepository,
                       FeatureRepository featureRepository,
                       StageRolePolicy stageRolePolicy,
                       RbacService rbacService) {
        this.requirementRepository = requirementRepository;
        this.blockRecordRepository = blockRecordRepository;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.stageApprovalRepository = stageApprovalRepository;
        this.generationTaskRepository = generationTaskRepository;
        this.phaseRecordRepository = phaseRecordRepository;
        this.featureRepository = featureRepository;
        this.stageRolePolicy = stageRolePolicy;
        this.rbacService = rbacService;
    }

    /** 聚合当前角色待办。 */
    public List<Map<String, Object>> todosOf(User user) {
        Set<String> roleCodes = rbacService.roleCodesOf(user.getId());
        List<Map<String, Object>> todos = new ArrayList<>();
        List<Requirement> active = requirementRepository.findByArchived(false);
        List<Long> activeIds = active.stream().map(Requirement::getId).toList();

        // 处方 4（4994 → ≤12）：进入循环前一次性预取四张表并按需求建 Map，
        // 循环体内不再出现任何「按需求/按记录」的单条查询。
        Map<Long, StageApproval> lastRejectByReq = new HashMap<>();
        if (!activeIds.isEmpty()) {
            for (StageApproval approval : stageApprovalRepository
                    .findByRequirementIdInAndActionOrderByOperateTimeDescIdDesc(activeIds, StageAction.REJECT)) {
                // 已按 operateTime DESC, id DESC 排好：每个需求的第一条即「最近一条打回」。
                // id 兜底不能省：同一毫秒内的多条打回 operateTime 相同，只按时间排会挑到中间那条。
                lastRejectByReq.putIfAbsent(approval.getRequirementId(), approval);
            }
        }
        Map<Long, List<GenerationTask>> runningByReq = new HashMap<>();
        if (!activeIds.isEmpty()) {
            for (GenerationTask task : generationTaskRepository.findByRequirementIdInAndStateIn(activeIds,
                    Set.of(GenerationState.PENDING, GenerationState.RUNNING))) {
                runningByReq.computeIfAbsent(task.getRequirementId(), k -> new ArrayList<>()).add(task);
            }
        }
        Map<Long, StageBlockRecord> pendingBlockByReq = new HashMap<>();
        for (StageBlockRecord block : blockRecordRepository.findByActionIsNullOrderByCreatedAtDesc()) {
            // 已按 createdAt 倒序：每个需求的第一条即「当前待处置阻断」（未处置记录应为个位数）
            pendingBlockByReq.putIfAbsent(block.getRequirementId(), block);
        }
        // STAGE_CONFIRM 文案里的「第 M 版」：打回记录关联的生成任务同样批量取
        List<Long> rejectTaskIds = lastRejectByReq.values().stream()
                .map(StageApproval::getGenerationTaskId).filter(Objects::nonNull).distinct().toList();
        Map<Long, GenerationTask> taskById = rejectTaskIds.isEmpty() ? Map.of()
                : generationTaskRepository.findAllById(rejectTaskIds).stream()
                .collect(Collectors.toMap(GenerationTask::getId, t -> t));
        Map<Long, Requirement> requirementById = active.stream()
                .collect(Collectors.toMap(Requirement::getId, r -> r));

        for (Requirement req : active) {
            RequirementStatus status = req.getStatus();
            StageApproval lastReject = lastRejectByReq.get(req.getId());
            // 4 个人工确认卡点
            if (status.isWaitingConfirm()) {
                MergedStageEnum stage = status.getStage();
                if (stage != null && stageRolePolicy.canConfirm(stage, roleCodes)) {
                    todos.add(todo(req, "STAGE_CONFIRM", stage.getLabel() + "待确认",
                            confirmDescription(stage, lastReject, taskById), stage.name()));
                }
            }
            // 打回升级：达上限且意见未闭环 → 提示改用人工出口
            if (lastReject != null && lastReject.getEscalationLevel() == EscalationLevel.FORCED_MANUAL
                    && lastReject.getRespondedAt() == null) {
                MergedStageEnum stage = stageOf(lastReject.getStage());
                if (stage != null && stageRolePolicy.canConfirm(stage, roleCodes)) {
                    todos.add(todo(req, "STAGE_ESCALATION",
                            stage.getLabel() + "打回已达上限，需人工介入",
                            "已连续打回 " + lastReject.getRejectSeq() + " 次，AI 重新生成已关闭，"
                                    + "请改用「转人工编辑」或「退回上一节点」", stage.name()));
                }
            }
            // 重做中：生成任务进行中，待办落给重做方角色
            todos.addAll(stageReworkTodos(req, roleCodes,
                    runningByReq.getOrDefault(req.getId(), List.of())));
            // 阻断处置
            if (status == RequirementStatus.BLOCKED) {
                StageBlockRecord block = pendingBlockByReq.get(req.getId());
                if (block != null) {
                    boolean canForce = stageRolePolicy.canBlockAction(
                            com.bank.aird.enums.BlockActionEnum.FORCE_PASS, roleCodes);
                    boolean canRetry = stageRolePolicy.canBlockAction(
                            com.bank.aird.enums.BlockActionEnum.RETRY, roleCodes);
                    if (canForce || canRetry) {
                        todos.add(todo(req, "BLOCK_HANDLE",
                                block.getStage().getLabel() + "已阻断",
                                "重试 " + block.getRetryRounds() + " 轮后仍未通过，请处置（放行/重试/终止）",
                                block.getStage().name()));
                    }
                }
            }
            // 需求补充材料（提交人视角）
            if (status == RequirementStatus.SUPPLEMENTING
                    && user.getId().equals(req.getSubmitterId())) {
                todos.add(todo(req, "SUPPLEMENT", "需求被打回补充材料",
                        "评审打回，请补充材料后重新提交", "REQ_REVIEW"));
            }
        }
        // 卡点⑥ 代码评审 approve 认领待办（牵头人视角，模式A/B 共用；对齐 07 §18.2）
        todos.addAll(claimTodosOf(user));
        // ⑫⑬ 特性级返工待办
        todos.addAll(featurePhaseReworkTodos(roleCodes, requirementById));
        return todos;
    }

    /**
     * 重做中待办：存在 PENDING/RUNNING 生成任务，且当前角色是该阶段的重做方。
     *
     * @param running 该需求进行中的生成任务（调用方批量预取后传入，避免逐需求查询）
     */
    private List<Map<String, Object>> stageReworkTodos(Requirement req, Set<String> roleCodes,
                                                       List<GenerationTask> running) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (running.isEmpty()) {
            return result;
        }
        for (GenerationTask task : running) {
            if (!stageRolePolicy.isRedoOwner(task.getStage(), roleCodes)) {
                continue;
            }
            String title = task.getStage().getLabel() + "重做中";
            String desc = (task.getState() == GenerationState.PENDING ? "已排入生成队列" : "AI 正在生成")
                    + "，完成后本页自动刷新"
                    + (task.getReasonText() == null ? "" : "；打回意见：" + task.getReasonText());
            Map<String, Object> item = todo(req, "STAGE_REWORK", title, desc, task.getStage().name());
            item.put("generationTaskId", task.getId());
            item.put("generationState", task.getState());
            result.add(item);
        }
        return result;
    }

    /** ⑫⑬ 特性级返工：退回态特性，返工方 = 开发 + 需求管理员 + QA（管理员放行）。 */
    private List<Map<String, Object>> featurePhaseReworkTodos(Set<String> roleCodes,
                                                              Map<Long, Requirement> requirementById) {
        List<Map<String, Object>> result = new ArrayList<>();
        boolean isRedoOwner = roleCodes.contains("PLATFORM_ADMIN")
                || roleCodes.contains("DEVELOPER")
                || roleCodes.contains("REQ_MANAGER")
                || roleCodes.contains("QA");
        if (!isRedoOwner) {
            return result;
        }
        List<FeaturePhaseRecord> rejected = new ArrayList<>(
                phaseRecordRepository.findBySubmitTestStatus(SubmitTestStatus.SUBMIT_TEST_REJECTED));
        for (FeaturePhaseRecord rec : phaseRecordRepository.findByUatStatus(UatStatus.UAT_REJECTED)) {
            if (rejected.stream().noneMatch(exist -> exist.getFeatureId().equals(rec.getFeatureId()))) {
                rejected.add(rec);
            }
        }
        if (rejected.isEmpty()) {
            return result;
        }
        // 批量取特性 + 需求（已归档需求不在 active 预取 Map 内时补一次 IN 查询，通常为 0）
        Map<Long, Feature> featureById = featureRepository.findAllById(
                        rejected.stream().map(FeaturePhaseRecord::getFeatureId).distinct().toList())
                .stream().collect(Collectors.toMap(Feature::getId, f -> f));
        List<Long> missingRequirementIds = rejected.stream()
                .map(FeaturePhaseRecord::getRequirementId)
                .filter(Objects::nonNull)
                .distinct()
                .filter(id -> !requirementById.containsKey(id))
                .toList();
        Map<Long, Requirement> reqMap = requirementById;
        if (!missingRequirementIds.isEmpty()) {
            Map<Long, Requirement> merged = new HashMap<>(requirementById);
            requirementRepository.findAllById(missingRequirementIds).forEach(r -> merged.put(r.getId(), r));
            reqMap = merged;
        }
        for (FeaturePhaseRecord rec : rejected) {
            Feature feature = featureById.get(rec.getFeatureId());
            if (feature == null || !feature.isActiveVersion()) {
                continue;
            }
            Requirement req = rec.getRequirementId() == null ? null : reqMap.get(rec.getRequirementId());
            boolean submitRejected = rec.getSubmitTestStatus() == SubmitTestStatus.SUBMIT_TEST_REJECTED;
            String title = feature.getCode() + " " + (submitRejected ? "提测退回" : "UAT 不通过");
            String reasonText = submitRejected ? rec.getSubmitTestRejectReason() : rec.getUatRejectReason();
            int round = submitRejected
                    ? (rec.getSubmitTestRejectRound() == null ? 0 : rec.getSubmitTestRejectRound())
                    : (rec.getUatRejectRound() == null ? 0 : rec.getUatRejectRound());
            String desc = "第 " + round + " 次退回"
                    + (reasonText == null ? "" : "；原因：" + reasonText)
                    + "；整改后可重新提测 / 重新标记 UAT 完成";
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", "FEATURE_PHASE_REWORK");
            item.put("requirementId", rec.getRequirementId());
            item.put("requirementCode", req == null ? "-" : req.getCode());
            item.put("requirementTitle", req == null ? "-" : req.getTitle());
            item.put("featureId", feature.getId());
            item.put("featureCode", feature.getCode());
            item.put("rejectRound", round);
            item.put("title", title);
            item.put("description", desc);
            item.put("stage", "SUBMIT_TEST");
            item.put("statusLabel", req == null ? "-" : req.getStatus().getLabel());
            item.put("updatedAt", rec.getUpdatedAt());
            result.add(item);
        }
        return result;
    }

    /** 卡点⑥ 代码评审 approve 认领待办（当前用户为牵头人的待认领任务）。 */
    private List<Map<String, Object>> claimTodosOf(User user) {
        List<Map<String, Object>> claimTodos = new ArrayList<>();
        for (CodeGenTask task : codeGenTaskRepository.findByClaimStatus(ClaimStatus.WAIT_APPROVE)) {
            if (task.getLeaderId() == null || !task.getLeaderId().equals(user.getId())) {
                continue;
            }
            long waitDays = task.getApproveWaitingSince() == null ? 0L
                    : Duration.between(task.getApproveWaitingSince(), Instant.now()).toDays();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", "CLAIM_APPROVE");
            m.put("requirementId", task.getRequirementId());
            m.put("codeGenTaskId", task.getId());
            m.put("repoId", task.getRepoId());
            m.put("mrUrl", task.getMrUrl());
            m.put("title", "等待你 approve 认领（代码评审环节，卡点⑥）");
            m.put("description", "请在 GitLab 对 MR 执行 approve：" + task.getMrUrl()
                    + "（已等待 " + waitDays + " 天）");
            m.put("stage", "CODE_REVIEW_APPROVE");
            m.put("waitDays", waitDays);
            m.put("updatedAt", task.getUpdatedAt());
            claimTodos.add(m);
        }
        return claimTodos;
    }

    public long countOf(User user) {
        return todosOf(user).size();
    }

    /**
     * 卡点待确认文案：有打回上下文时说明「第几版、响应了第几次意见」，否则用默认按钮文案。
     *
     * @param taskById 打回记录关联的生成任务（调用方批量预取，避免逐条 findById）
     */
    private String confirmDescription(MergedStageEnum stage, StageApproval lastReject,
                                      Map<Long, GenerationTask> taskById) {
        if (lastReject == null || lastReject.getRejectTarget() == null
                || !stage.name().equals(lastReject.getStage()) || lastReject.getRespondedAt() == null) {
            return "请点击「" + stage.getConfirmButtonText() + "」完成确认推进";
        }
        GenerationTask task = lastReject.getGenerationTaskId() == null ? null
                : taskById.get(lastReject.getGenerationTaskId());
        String versionText = task == null || task.getVersionTo() == null
                ? "" : "第 " + task.getVersionTo() + " 版";
        return "已按第 " + lastReject.getRejectSeq() + " 次打回意见生成" + versionText
                + "（" + lastReject.getRejectTarget().getLabel() + "），待你复核后点击「"
                + stage.getConfirmButtonText() + "」";
    }

    private MergedStageEnum stageOf(String stageName) {
        if (stageName == null) {
            return null;
        }
        for (MergedStageEnum candidate : MergedStageEnum.values()) {
            if (candidate.name().equals(stageName)) {
                return candidate;
            }
        }
        return null;
    }

    private Map<String, Object> todo(Requirement req, String type, String title, String desc, String stage) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("requirementId", req.getId());
        m.put("requirementCode", req.getCode());
        m.put("requirementTitle", req.getTitle());
        m.put("title", title);
        m.put("description", desc);
        m.put("stage", stage);
        m.put("statusLabel", req.getStatus().getLabel());
        m.put("updatedAt", req.getUpdatedAt());
        return m;
    }
}
