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

    public StageConfirmService(RequirementRepository requirementRepository,
                               StateMachineService stateMachine,
                               StageRolePolicy stageRolePolicy,
                               PipelineService pipelineService,
                               StageApprovalRepository stageApprovalRepository,
                               RbacService rbacService,
                               IdGenerator idGenerator,
                               StageRejectService stageRejectService,
                               RepoScopeResolver repoScopeResolver) {
        this.requirementRepository = requirementRepository;
        this.stateMachine = stateMachine;
        this.stageRolePolicy = stageRolePolicy;
        this.pipelineService = pipelineService;
        this.stageApprovalRepository = stageApprovalRepository;
        this.rbacService = rbacService;
        this.idGenerator = idGenerator;
        this.stageRejectService = stageRejectService;
        this.repoScopeResolver = repoScopeResolver;
    }

    /**
     * 确认放行（①③④⑧）。
     *
     * @param stageKey REQ_REVIEW / SPEC_REVIEW / FEATURE_STORY / TEST_REPORT
     */
    @Transactional
    public Requirement confirm(Long requirementId, String stageKey, User operator, String comment) {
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
        writeApproval(requirement.getId(), stage, StageAction.APPROVE, operator, comment);
        // 触发后续 AI 自动编排
        switch (stage) {
            case REQUIREMENT_REVIEW -> pipelineService.afterReqReviewConfirmed(requirement);
            case SPEC_REVIEW -> pipelineService.afterSpecReviewConfirmed(requirement);
            case FEATURE_STORY -> pipelineService.afterFeatureStoryConfirmed(requirement);
            case TEST_REPORT -> {
                // ⑧ 确认完成 = 全流程完成，需求 → 已完成（终态），特性可进入提测（12 阶段）
            }
            default -> throw new IllegalStateException("非卡点阶段");
        }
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

    private void writeApproval(Long requirementId, MergedStageEnum stage, StageAction action,
                               User operator, String comment) {
        writeApprovalRecord(requirementId, stage.name(), action, operator, comment);
    }

    /** 通用留痕写入（支持非 MergedStageEnum 卡点类型，如 LOCAL_CODE_GEN_CONFIRM）。 */
    private void writeApprovalRecord(Long requirementId, String stageName, StageAction action,
                                     User operator, String comment) {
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
