package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageBlockRecord;
import com.bank.aird.entity.User;
import com.bank.aird.enums.BlockActionEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageBlockRecordRepository;
import com.bank.aird.service.repo.RepoScopeResolver;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Set;

/**
 * 阻断处置服务：放行（FORCE_PASS，必填原因）/ 重试（RETRY）/ 终止（TERMINATE）。
 */
@Service
public class BlockHandlerService {

    private final RequirementRepository requirementRepository;
    private final StageBlockRecordRepository blockRecordRepository;
    private final StateMachineService stateMachine;
    private final StageRolePolicy stageRolePolicy;
    private final PipelineService pipelineService;
    private final RbacService rbacService;
    private final RepoScopeResolver repoScopeResolver;

    public BlockHandlerService(RequirementRepository requirementRepository,
                               StageBlockRecordRepository blockRecordRepository,
                               StateMachineService stateMachine,
                               StageRolePolicy stageRolePolicy,
                               PipelineService pipelineService,
                               RbacService rbacService,
                               RepoScopeResolver repoScopeResolver) {
        this.requirementRepository = requirementRepository;
        this.blockRecordRepository = blockRecordRepository;
        this.stateMachine = stateMachine;
        this.stageRolePolicy = stageRolePolicy;
        this.pipelineService = pipelineService;
        this.rbacService = rbacService;
        this.repoScopeResolver = repoScopeResolver;
    }

    /**
     * 阻断处置。
     *
     * @param action FORCE_PASS / RETRY / TERMINATE
     * @param reason 放行原因（FORCE_PASS 必填）
     */
    @Transactional
    public Requirement handle(Long requirementId, String actionKey, User operator, String reason) {
        BlockActionEnum action;
        try {
            action = BlockActionEnum.valueOf(actionKey);
        } catch (Exception e) {
            throw new BusinessException(400, "非法处置动作: " + actionKey + "（FORCE_PASS/RETRY/TERMINATE）");
        }
        Requirement requirement = requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        if (requirement.getStatus() != RequirementStatus.BLOCKED) {
            throw BusinessException.conflict("需求当前非阻断状态（" + requirement.getStatus().getLabel() + "），不可处置");
        }
        StageBlockRecord record = pipelineService.currentBlock(requirementId);
        if (record == null) {
            throw BusinessException.conflict("未找到待处置的阻断记录");
        }
        Set<String> roleCodes = rbacService.roleCodesOf(operator.getId());
        if (!stageRolePolicy.canBlockAction(action, roleCodes)) {
            throw BusinessException.forbidden("当前角色无权执行「" + action + "」处置");
        }
        if (action == BlockActionEnum.FORCE_PASS && (reason == null || reason.isBlank())) {
            throw new BusinessException(400, "放行原因必填");
        }
        // ④ 门禁（P0#3）：阻断放行与「④ 确认」同一判据，必须放在写 stage_block_record 与任何
        // stateMachine.transition 之前（铁律 5）。被拒时需求仍是 BLOCKED、blockRecord.action 仍为 null，
        // 用户补齐仓库后可原地重试，不会留下「已处置但没推进」的脏记录。
        if (action == BlockActionEnum.FORCE_PASS) {
            repoScopeResolver.assertRepoScopeConfirmed(requirementId, "阻断放行");
        }

        record.setAction(action);
        record.setOperatorId(operator.getId());
        record.setOperatorName(operator.getName());
        record.setOperateTime(Instant.now());
        blockRecordRepository.save(record);

        RequirementStatus inProgressOfStage = switch (record.getStage()) {
            case CODE_GEN_REVIEW -> RequirementStatus.CODE_GEN_REVIEWING;
            case UNIT_TEST_VERIFY -> RequirementStatus.UNIT_TEST_VERIFYING;
            case API_CASE_TEST -> RequirementStatus.API_CASE_TESTING;
            default -> throw new IllegalStateException("非自闭环阻断阶段");
        };

        switch (action) {
            case FORCE_PASS -> {
                record.setForcedPass(true);
                record.setForcedPassReason(reason);
                blockRecordRepository.save(record);
                // 强制进入下一阶段（不再自动评审）
                RequirementStatus next = switch (record.getStage()) {
                    case CODE_GEN_REVIEW -> RequirementStatus.UNIT_TEST_VERIFYING;
                    case UNIT_TEST_VERIFY -> RequirementStatus.API_CASE_TESTING;
                    case API_CASE_TEST -> RequirementStatus.REPORT_GENERATING;
                    default -> throw new IllegalStateException();
                };
                stateMachine.transition(requirement, inProgressOfStage, operator.getId(),
                        operator.getName(), "BLOCK_FORCE_PASS", java.util.Map.of("reason", reason));
                stateMachine.transition(requirement, next, operator.getId(),
                        operator.getName(), "FORCE_PASS_ADVANCE", "阻断放行进入下一阶段");
                // 继续后续自闭环链 / 报告生成
                if (next == RequirementStatus.REPORT_GENERATING) {
                    pipelineService.generateTestReport(requirement);
                    stateMachine.transition(requirement, RequirementStatus.REPORT_PENDING_CONFIRM,
                            null, "AI", "TEST_REPORT_GENERATED", "AI 生成测试报告成功");
                } else {
                    pipelineService.runAutoLoopChain(requirement, null);
                }
            }
            case RETRY -> {
                stateMachine.transition(requirement, inProgressOfStage, operator.getId(),
                        operator.getName(), "BLOCK_RETRY", "阻断后人工重试（轮次归零）");
                pipelineService.runAutoLoopChain(requirement, null);
            }
            case TERMINATE -> {
                stateMachine.transition(requirement, RequirementStatus.TERMINATED, operator.getId(),
                        operator.getName(), "BLOCK_TERMINATE", java.util.Map.of("reason", reason == null ? "" : reason));
            }
        }
        return requirementRepository.save(requirement);
    }
}
