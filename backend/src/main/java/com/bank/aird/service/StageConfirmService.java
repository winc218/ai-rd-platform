package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.entity.User;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.service.repo.RepoScopeResolver;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

/**
 * 4 处人工确认卡点统一服务：confirm / reject。
 *
 * <p>校验链：RBAC 权限点（Controller @PreAuthorize）+ StageRolePolicy 角色（本类双重校验）→
 * 状态机 transition → StageApproval/AuditLog 留痕 → 触发下一阶段 AI 自动编排。</p>
 */
@Service
public class StageConfirmService {

    /** 卡点 → 卡点所需状态映射。 */
    private static final Map<MergedStageEnum, RequirementStatus> GATE_STATUS = Map.of(
            MergedStageEnum.REQUIREMENT_REVIEW, RequirementStatus.PENDING_REVIEW,
            MergedStageEnum.SPEC_REVIEW, RequirementStatus.SPEC_PENDING_REVIEW,
            MergedStageEnum.FEATURE_STORY, RequirementStatus.FEATURE_STORY_PENDING_CONFIRM,
            MergedStageEnum.TEST_REPORT, RequirementStatus.REPORT_PENDING_CONFIRM);

    private final RequirementRepository requirementRepository;
    private final StateMachineService stateMachine;
    private final StageRolePolicy stageRolePolicy;
    private final PipelineService pipelineService;
    private final StageApprovalRepository stageApprovalRepository;
    private final RbacService rbacService;
    private final IdGenerator idGenerator;
    private final StageRejectService stageRejectService;
    private final RepoScopeResolver repoScopeResolver;
    /** v1.2：§7.3 needsHumanConfirm 的查询来源（此前该标记无人消费）。 */
    private final com.bank.aird.ai.AiRunQueryService aiRunQueryService;
    /** v1.2：自动编排派发（SYNC 内联 / ASYNC 建任务）。 */
    private final AiOrchestrationDispatcher orchestrationDispatcher;
    /** V45：⑧ 前置门禁（AC 验收核验）。 */
    private final com.bank.aird.service.acceptance.AcceptanceQueryService acceptanceQueryService;
    /** V45：门禁开关（⑧ 是否阻断、留痕写 GATE_OFF/GATE_PASS）。 */
    private final com.bank.aird.config.AcceptanceConfig acceptanceConfig;

    public StageConfirmService(RequirementRepository requirementRepository,
                               StateMachineService stateMachine,
                               StageRolePolicy stageRolePolicy,
                               PipelineService pipelineService,
                               StageApprovalRepository stageApprovalRepository,
                               RbacService rbacService,
                               IdGenerator idGenerator,
                               StageRejectService stageRejectService,
                               RepoScopeResolver repoScopeResolver,
                               com.bank.aird.ai.AiRunQueryService aiRunQueryService,
                               AiOrchestrationDispatcher orchestrationDispatcher,
                               com.bank.aird.service.acceptance.AcceptanceQueryService acceptanceQueryService,
                               com.bank.aird.config.AcceptanceConfig acceptanceConfig) {
        this.requirementRepository = requirementRepository;
        this.stateMachine = stateMachine;
        this.stageRolePolicy = stageRolePolicy;
        this.pipelineService = pipelineService;
        this.stageApprovalRepository = stageApprovalRepository;
        this.rbacService = rbacService;
        this.idGenerator = idGenerator;
        this.stageRejectService = stageRejectService;
        this.repoScopeResolver = repoScopeResolver;
        this.aiRunQueryService = aiRunQueryService;
        this.orchestrationDispatcher = orchestrationDispatcher;
        this.acceptanceQueryService = acceptanceQueryService;
        this.acceptanceConfig = acceptanceConfig;
    }

    /**
     * 确认放行（①③④⑧）。
     *
     * <p><b>保留 4 参重载</b>以兼容既有调用与回归用例；{@code humanReviewed} 缺省为
     * {@code true}（既有调用方没有"需人工核对"的语义，视作已核对，行为零漂移）。
     * 需要严格执行 §7.3 校验的入口（Controller）走 5 参重载。</p>
     *
     * @param stageKey REQ_REVIEW / SPEC_REVIEW / FEATURE_STORY / TEST_REPORT
     */
    @Transactional
    public Requirement confirm(Long requirementId, String stageKey, User operator, String comment) {
        return confirm(requirementId, stageKey, operator, comment, true);
    }

    /**
     * 确认放行（带「已人工核对」标记）。
     *
     * @param humanReviewed 确认人是否已勾选「已人工核对」；当阶段产物有
     *                      {@code needsHumanConfirm=true} 时必须为 {@code true}，否则 409
     */
    @Transactional
    public Requirement confirm(Long requirementId, String stageKey, User operator, String comment,
                               boolean humanReviewed) {
        MergedStageEnum stage = parseStage(stageKey);
        Requirement requirement = getOrThrow(requirementId);
        // 双重校验：StageRolePolicy 角色（RBAC 权限点由 Controller @PreAuthorize 承担）
        Set<String> roleCodes = rbacService.roleCodesOf(operator.getId());
        if (!stageRolePolicy.canConfirm(stage, roleCodes)) {
            throw BusinessException.forbidden("当前角色无权确认该阶段（需 " +
                    (stage.getConfirmRole() == null ? "-" : stage.getConfirmRole().name()) + "）");
        }
        // 卡点状态校验：未处于 WAITING_CONFIRM 则 409
        RequirementStatus expected = GATE_STATUS.get(stage);
        if (requirement.getStatus() != expected) {
            throw BusinessException.conflict("当前阶段状态为「" + requirement.getStatus().getLabel()
                    + "」，不在待确认状态（需「" + expected.getLabel() + "」）");
        }
        // ④ 前置门禁（本次新增）：本需求涉及仓库未确认 → 409 阻断。
        // 位置刻意放在 stateMachine.transition 之前：抛异常时需求仍是 ④ 待确认态，
        // 不写 StageApproval、不触发 ⑤⑥⑦⑧ 自闭环（PipelineService.afterFeatureStoryConfirmed 不会被调用）。
        if (stage == MergedStageEnum.FEATURE_STORY) {
            repoScopeResolver.assertRepoScopeConfirmedBeforeFeatureConfirm(requirementId);
        }
        // 【V45】⑧ 前置门禁（PRD §4.4）。与 ④ 完全同型：位置在 stateMachine.transition 之前 →
        // 抛 409 时需求仍是 ⑧ 待确认、不写 StageApproval、不触发 dispatchAutoAdvance。
        // 顺序铁律（三层后果不同，各有一条断言 AcceptanceReportGateOrderTest）：
        //   放在「角色校验」之前 → 未授权用户能读到 AC 明细（业务状态泄露）
        //   放在「状态校验」之前 → 需求还没到 ⑧ 就报 AC 明细（错误阶段泄露）
        //   放在「transition」之后 → 状态已变、审批已写（数据损坏）
        // 放在 needsHumanReviewed 之前：先补齐业务事实，再看解析质量兜底——否则用户先勾了
        // 「已人工核对」，勾完才被告知 AC 没验收，那次勾选白做。
        if (stage == MergedStageEnum.TEST_REPORT) {
            acceptanceQueryService.assertGatePass(requirement);
        }
        // v1.2 §7.3：AI 产物「需人工确认」（L4/L5 解析降级）时，确认人必须显式勾选「已人工核对」。
        // 位置同样在 transition 之前：抛 409 时状态未变，不会出现"提示失败但数据已改"的错觉。
        assertHumanReviewedWhenRequired(requirementId, stage, humanReviewed);
        // 状态机流转 + 留痕
        RequirementStatus approvedStatus = switch (stage) {
            case REQUIREMENT_REVIEW -> RequirementStatus.REVIEWED;
            case SPEC_REVIEW -> RequirementStatus.SPEC_APPROVED;
            case FEATURE_STORY -> RequirementStatus.FEATURE_STORY_CONFIRMED;
            case TEST_REPORT -> RequirementStatus.COMPLETED;
            default -> throw new IllegalStateException("非卡点阶段");
        };
        stateMachine.transition(requirement, approvedStatus, operator.getId(), operator.getName(),
                "STAGE_CONFIRM", Map.of("stage", stage.name(), "comment", comment == null ? "" : comment));
        // 【V45】⑧ 的这门确认要在同一条审批行上写门禁结论（PRD A4）：
        //   GATE_OFF：关闭时也写，但快照列**必须为 SQL NULL**（关闭态不统计——留个 0 会被读成
        //            "统计了，0 条未满足"）；其它阶段、其它动作一律 null。
        //   另起一行会污染「⑧ 确认了几次」这个数；写进 comment 会让机器事实寄生在人工可编辑字段上。
        boolean gateStage = stage == MergedStageEnum.TEST_REPORT;
        String gateResult = gateStage
                ? (acceptanceConfig.isGateEnabled() ? "GATE_PASS" : "GATE_OFF")
                : null;
        String gateSnapshot = gateStage && acceptanceConfig.isGateEnabled()
                ? com.bank.aird.common.JsonUtil.toJson(acceptanceQueryService.gateSnapshot(requirement.getId()))
                : null;
        writeApprovalRecord(requirement.getId(), stage.name(), StageAction.APPROVE, operator, comment,
                gateResult, gateSnapshot);
        // 触发后续 AI 自动编排。
        // v1.2（D4/A 方案）：改走 AiOrchestrationDispatcher —— SYNC 内联（与 v1.1 逐字一致），
        // ASYNC 只建任务 + 派发（真实模型下确认接口不再被 60s 超时打断）。
        // 顺序铁律：transition → writeApproval → 才是 dispatch，三者相对位置不可换。
        orchestrationDispatcher.dispatchAutoAdvance(requirement, stage, operator.getId());
        return requirementRepository.save(requirement);
    }

    /**
     * 打回（附原因）——<b>保留 4 参重载以兼容既有调用与 218 个既有测试</b>，
     * 实际逻辑全部委派给 {@link StageRejectService}（去向矩阵 / 连续次数 / 阈值升级 / 异步生成）。
     *
     * <p>①→补充材料；③→（按去向）需规异步重生成 / 退回 ① / 人工编辑；
     * ④→版本化重生成 / 退回 ③ / 人工编辑；⑧→退回 ⑤ 重跑。</p>
     */
    @Transactional
    public Requirement reject(Long requirementId, String stageKey, User operator, String reason) {
        return stageRejectService.reject(requirementId, stageKey, operator, reason);
    }

    /** ① 打回后补充材料重新提交（业务需求提出人/需求管理员）。 */
    @Transactional
    public Requirement resubmit(Long requirementId, User operator) {
        Requirement requirement = getOrThrow(requirementId);
        if (requirement.getStatus() != RequirementStatus.SUPPLEMENTING) {
            throw BusinessException.conflict("仅「需求补充材料中」状态可重新提交");
        }
        stateMachine.transition(requirement, RequirementStatus.PENDING_REVIEW,
                operator.getId(), operator.getName(), "RESUBMIT", "补充材料后重新提交评审");
        writeApproval(requirement.getId(), MergedStageEnum.REQUIREMENT_REVIEW, StageAction.SUBMIT, operator, "重新提交");
        pipelineService.runInitialReview(requirement);
        return requirementRepository.save(requirement);
    }

    /** 模式B 本地代码生成确认卡点类型（复用既有卡点机制，对齐 07 §3.3 / §4.4）。 */
    public static final String LOCAL_CODE_GEN_CONFIRM = "LOCAL_CODE_GEN_CONFIRM";

    /** 卡点⑥ 代码评审 approve 认领卡点类型（落点阶段⑤尾段，复用既有卡点机制，对齐 07 §18.3）。 */
    public static final String CODE_REVIEW_APPROVE = "CODE_REVIEW_APPROVE";

    /**
     * 模式B 本地代码生成放行（{@code LOCAL_CODE_GEN_CONFIRM} 卡点）。
     *
     * <p>唯一放行依据 = GitLab 回查通过（{@code gitlabVerified=true}），由
     * {@code LocalAgentGenCoordinator} 在回查通过后调用。复用既有卡点机制：{@link StageRolePolicy}
     * 角色校验 + {@code StageApproval(action=APPROVE)} 留痕。</p>
     *
     * <p><b>不改变原 ①③④⑧ 语义</b>：需求状态仍停留 ⑤ 代码生成评审中（双模式子态由 {@code CodeGenTask.status} 承载），
     * 本方法不触发 {@link StateMachineService#transition}。</p>
     */
    @Transactional
    public void confirmLocalCodeGen(Long requirementId, Long codeGenTaskId, User operator, String comment) {
        getOrThrow(requirementId);
        Set<String> roleCodes = rbacService.roleCodesOf(operator.getId());
        if (!stageRolePolicy.canLocalCodeGenConfirm(roleCodes)) {
            throw BusinessException.forbidden(
                    "当前角色无权确认模式B 本地代码生成放行（需 DEVELOPER / REQ_MANAGER）");
        }
        if (comment == null || comment.isBlank()) {
            throw new BusinessException(400, "模式B 人工放行必须填写原因（#22=C）");
        }
        writeApprovalRecord(requirementId, LOCAL_CODE_GEN_CONFIRM, StageAction.APPROVE, operator,
                comment + "（taskId=" + codeGenTaskId + "）");
    }

    /**
     * 卡点⑥ 代码评审 approve 认领放行（{@code CODE_REVIEW_APPROVE}）。
     *
     * <p><b>非人工按钮触发</b>：由 {@code CodeGenClaimService} 在<b>回查感知牵头人已在 GitLab
     * approve 且归属校验通过</b>后内部调用。复用既有卡点机制：{@link StageRolePolicy} 角色校验 +
     * {@code StageApproval(action=APPROVE)} 留痕。</p>
     *
     * <p><b>不改变原 ①③④⑧ 语义</b>：需求状态仍停留 ⑤ 代码生成评审中（认领子态由 {@code CodeGenTask.claimStatus}
     * 承载），本方法<b>不触发</b> {@link StateMachineService#transition}；进入阶段⑥
     * {@code UNIT_TEST_VERIFY} 由 {@code StateMachineService} 的 {@code ClaimGate} 在全部仓库认领后放行。</p>
     *
     * @param approver 认领人（=牵头人本人）
     */
    @Transactional
    public void confirmCodeReviewApprove(Long requirementId, Long codeGenTaskId, User approver, String comment) {
        getOrThrow(requirementId);
        Set<String> roleCodes = rbacService.roleCodesOf(approver.getId());
        if (!stageRolePolicy.canCodeReviewApprove(roleCodes)) {
            throw BusinessException.forbidden(
                    "当前角色无权确认代码评审 approve 认领（需 DEVELOPER / REQ_MANAGER）");
        }
        writeApprovalRecord(requirementId, CODE_REVIEW_APPROVE, StageAction.APPROVE, approver,
                (comment == null ? "" : comment) + "（taskId=" + codeGenTaskId + "）");
    }

    /**
     * §7.3：阶段产物若被解析链判定「需人工确认」（L4/L5 降级），确认人必须显式勾选「已人工核对」。
     *
     * <p><b>为什么必须在这里（transition 之前）</b>：若放在 transition 之后，状态已经流转、
     * StageApproval 已经写库，再抛 409 会让用户看到"操作失败"但数据其实已变——比不拦更糟。</p>
     *
     * <p>数据来源：{@code skill_execution_log} 中该需求该阶段最近一条成功记录里的
     * {@code exec_result_json.needsHumanConfirm}。查不到记录（例如还没跑过 AI）→
     * <b>不阻塞</b>；但记录在、键却缺失（写的人没说）→ <b>拦</b>。</p>
     */
    private void assertHumanReviewedWhenRequired(Long requirementId, MergedStageEnum stage,
                                                 Boolean humanReviewed) {
        if (Boolean.TRUE.equals(humanReviewed)) {
            return;
        }
        // 显式 Boolean.TRUE 比较：null（不知道）必须走拦下这条分支，不能用自动拆箱——
        // 拆箱会抛 NPE，用户看到的是 500 而不是「请勾选已人工核对」。
        if (Boolean.TRUE.equals(aiRunQueryService.needsHumanConfirm(requirementId, stage))) {
            throw BusinessException.conflict(
                    "该阶段 AI 产物为「需人工确认」（解析降级）：请先核对内容并勾选「已人工核对」后再确认");
        }
    }

    private void writeApproval(Long requirementId, MergedStageEnum stage, StageAction action,                               User operator, String comment) {
        writeApprovalRecord(requirementId, stage.name(), action, operator, comment);
    }

    /** 通用留痕写入（支持非 MergedStageEnum 卡点类型，如 LOCAL_CODE_GEN_CONFIRM）。 */
    private void writeApprovalRecord(Long requirementId, String stageName, StageAction action,
                                     User operator, String comment) {
        writeApprovalRecord(requirementId, stageName, action, operator, comment, null, null);
    }

    /**
     * 通用留痕写入 + ⑧ 门禁判定（V45）。
     *
     * <p><b>保留 5 参重载</b>是为了让既有 5 个调用点零改动：它们的门禁两列必须为 null
     * （①③④ 的确认、全部打回、历史行都不属于 ⑧ 门禁）。</p>
     *
     * @param gateResult        {@code GATE_OFF} / {@code GATE_PASS}；非 ⑧ 阶段传 null
     * @param gateSnapshotJson  通过时的计数快照；{@code GATE_OFF} 时必须为 null
     */
    private void writeApprovalRecord(Long requirementId, String stageName, StageAction action,
                                     User operator, String comment,
                                     String gateResult, String gateSnapshotJson) {
        StageApproval approval = new StageApproval();
        approval.setId(idGenerator.nextId());
        approval.setRequirementId(requirementId);
        approval.setStage(stageName);
        approval.setAction(action);
        approval.setOperatorId(operator.getId());
        approval.setOperatorName(operator.getName());
        approval.setOperatorRole(operator.getRole());
        approval.setOperateTime(Instant.now());
        approval.setComment(comment);
        approval.setAcceptanceGateResult(gateResult);
        approval.setAcceptanceGateSnapshotJson(gateSnapshotJson);
        stageApprovalRepository.save(approval);
    }

    private MergedStageEnum parseStage(String stageKey) {
        return switch (stageKey) {
            case "REQ_REVIEW" -> MergedStageEnum.REQUIREMENT_REVIEW;
            case "SPEC_REVIEW" -> MergedStageEnum.SPEC_REVIEW;
            case "FEATURE_STORY" -> MergedStageEnum.FEATURE_STORY;
            case "TEST_REPORT" -> MergedStageEnum.TEST_REPORT;
            default -> throw new BusinessException(400, "非法确认阶段: " + stageKey
                    + "（合法值：REQ_REVIEW/SPEC_REVIEW/FEATURE_STORY/TEST_REPORT）");
        };
    }

    private Requirement getOrThrow(Long id) {
        return requirementRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + id));
    }
}
