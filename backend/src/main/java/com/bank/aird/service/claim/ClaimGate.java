package com.bank.aird.service.claim;

import com.bank.aird.config.ClaimConfig;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.service.AuditLogService;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 认领门禁（对齐 07 §18.5 / §16.7.2）。
 *
 * <p>在 {@code StateMachineService.transition()} <b>进入 8 阶段⑥ {@code UNIT_TEST_VERIFY}</b> 前置校验：
 * 该需求所有涉及仓库任务 {@code claimed=true} 方放行；未认领 → 抛 {@link ClaimBlockedException}。</p>
 *
 * <p><b>空集放行（legacy 兼容）</b>：无 {@code CodeGenTask} 的需求直接放行；但若该需求<b>本应经过代码生成</b>
 * （来源态曾为 {@code CODE_GEN_REVIEWING}）却无任务，则写 {@code AuditLog} 告警（P2-5，保持放行行为不变）。</p>
 *
 * <p><b>边界（§18.8）</b>：本门禁仅阻断「平台流程不推进到阶段⑥」，<b>无法阻止绕过平台直接合并 MR</b>；
 * 绕过检测由 {@code ClaimConsistencyInspector} 事后巡检兜底。</p>
 *
 * <p><b>开关</b>：{@code app.claim.enforce-claim}（默认 true，#59=A）；
 * {@code app.codegen.claim-require-all-repos}（默认 true）控制多仓库严格门槛（§18.6）。</p>
 */
@Component
public class ClaimGate {

    private final CodeGenTaskRepository codeGenTaskRepository;
    private final RequirementRepository requirementRepository;
    private final AuditLogService auditLogService;
    private final ClaimConfig claimConfig;

    public ClaimGate(CodeGenTaskRepository codeGenTaskRepository,
                     RequirementRepository requirementRepository,
                     AuditLogService auditLogService,
                     ClaimConfig claimConfig) {
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.requirementRepository = requirementRepository;
        this.auditLogService = auditLogService;
        this.claimConfig = claimConfig;
    }

    /**
     * 断言需求可进入阶段⑥（全部涉及仓库已认领）。
     *
     * @param requirementId 需求
     * @throws ClaimBlockedException 存在未认领任务（携带未认领清单）
     */
    public void assertClaimable(Long requirementId) {
        if (!claimConfig.isEnforce()) {
            return;
        }
        List<CodeGenTask> tasks = codeGenTaskRepository.findByRequirementId(requirementId);
        // 未走代码生成流程的需求（无任务）→ 门禁不适用，放行（保障既有链路不受影响）
        if (tasks.isEmpty()) {
            // 【P2-5】空集放行为必要妥协，但若需求本应经过代码生成却无任务，属潜在 fail-open → 写审计告警。
            warnEmptySetIfExpected(requirementId);
            return;
        }
        List<CodeGenTask> unclaimed = tasks.stream()
                .filter(t -> !Boolean.TRUE.equals(t.getClaimed()))
                .toList();
        if (unclaimed.isEmpty()) {
            return;
        }
        if (!claimConfig.isRequireAllRepos() && unclaimed.size() < tasks.size()) {
            // 宽松门槛：允许部分仓库先行（至少一个已认领即放行，对齐 §18.6「关闭则允许部分先行」）
            return;
        }
        List<String> detail = unclaimed.stream()
                .map(t -> t.getRepoId() + ":" + t.getMrUrl())
                .toList();
        throw new ClaimBlockedException("等待牵头人在 GitLab approve 认领后方可推进", detail);
    }

    /**
     * 空集放行时的审计告警（P2-5）：需求来源态曾为 {@code CODE_GEN_REVIEWING}（本应经过代码生成）
     * 却无 {@code CodeGenTask} → 记录 {@code CLAIM_GATE_EMPTY_SET} 告警，供一致性巡检范围纳入。
     */
    private void warnEmptySetIfExpected(Long requirementId) {
        Requirement requirement = requirementRepository.findById(requirementId).orElse(null);
        if (requirement != null && requirement.getStatus() == RequirementStatus.CODE_GEN_REVIEWING) {
            auditLogService.log(requirementId, null, "SYSTEM", "CLAIM_GATE_EMPTY_SET",
                    RequirementStatus.CODE_GEN_REVIEWING.name(), RequirementStatus.UNIT_TEST_VERIFYING.name(),
                    Map.of("requirementId", requirementId,
                            "warning", "需求本应经过代码生成（CODE_GEN_REVIEWING）但无 CodeGenTask，"
                                    + "认领门禁空集放行（fail-open）；建议纳入一致性巡检"));
        }
    }

    /** 是否满足门槛（不抛异常，供查询视图展示）。 */
    public boolean isSatisfied(Long requirementId) {
        try {
            assertClaimable(requirementId);
            return true;
        } catch (ClaimBlockedException e) {
            return false;
        }
    }

    /** 未认领任务清单（供视图/巡检）。 */
    public List<CodeGenTask> unclaimedTasks(Long requirementId) {
        return codeGenTaskRepository.findByRequirementId(requirementId).stream()
                .filter(t -> !Boolean.TRUE.equals(t.getClaimed()))
                .toList();
    }
}
