package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.service.claim.ClaimGate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 需求状态机：所有状态流转必须经 {@link #transition}，守卫函数统一校验。
 */
@Service
public class StateMachineService {

    /** 合法流转表。 */
    private static final Map<RequirementStatus, Set<RequirementStatus>> TRANSITIONS = Map.ofEntries(
            Map.entry(RequirementStatus.PENDING_REVIEW,
                    EnumSet.of(RequirementStatus.REVIEWED, RequirementStatus.SUPPLEMENTING)),
            Map.entry(RequirementStatus.SUPPLEMENTING,
                    EnumSet.of(RequirementStatus.PENDING_REVIEW)),
            Map.entry(RequirementStatus.REVIEWED,
                    EnumSet.of(RequirementStatus.SPEC_GENERATING)),
            Map.entry(RequirementStatus.SPEC_GENERATING,
                    EnumSet.of(RequirementStatus.SPEC_PENDING_REVIEW,
                            // v1.2 失败恢复：异步生成任务失败后必须能把需求从「生成中」拉回，
                            // 否则永久卡在「需规生成中」（用户既不能确认也不能打回）。
                            // 回到 REVIEWED 表示「① 已确认、② 未产出」，用户可重新触发 ② 或打回 ①。
                            RequirementStatus.REVIEWED,
                            RequirementStatus.SPEC_APPROVED,
                            RequirementStatus.BLOCKED)),
            // 【打回新增 ①】③ 打回 BACK_TO_PREV（退回 ① 需求补充材料）：
            // 复用既有「补充材料 → 重新提交」链路，下游全通
            Map.entry(RequirementStatus.SPEC_PENDING_REVIEW,
                    EnumSet.of(RequirementStatus.SPEC_APPROVED, RequirementStatus.SPEC_GENERATING,
                            RequirementStatus.SUPPLEMENTING)),
            Map.entry(RequirementStatus.SPEC_APPROVED,
                    EnumSet.of(RequirementStatus.FEATURE_STORY_GENERATING)),
            Map.entry(RequirementStatus.FEATURE_STORY_GENERATING,
                    EnumSet.of(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM,
                            // v1.2 失败恢复（同 SPEC_GENERATING）：回退到「③ 已确认、④ 未产出」。
                            RequirementStatus.SPEC_APPROVED,
                            RequirementStatus.BLOCKED)),
            // 【打回新增 ②】④ 打回 BACK_TO_PREV（退回 ③ 需规评审）；③ 再确认即触发 ④ 重生成
            Map.entry(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM,
                    EnumSet.of(RequirementStatus.FEATURE_STORY_CONFIRMED, RequirementStatus.FEATURE_STORY_GENERATING,
                            RequirementStatus.SPEC_PENDING_REVIEW)),
            Map.entry(RequirementStatus.FEATURE_STORY_CONFIRMED,
                    EnumSet.of(RequirementStatus.CODE_GEN_REVIEWING)),
            Map.entry(RequirementStatus.CODE_GEN_REVIEWING,
                    EnumSet.of(RequirementStatus.UNIT_TEST_VERIFYING, RequirementStatus.BLOCKED,
                            // v1.2 失败恢复：⑤⑥⑦⑧ 自闭环失败时回到「④ 待确认」，
                            // 用户可重新确认 ④ 重试，而不是永久停在「代码生成评审中」。
                            RequirementStatus.FEATURE_STORY_PENDING_CONFIRM)),
            Map.entry(RequirementStatus.UNIT_TEST_VERIFYING,
                    EnumSet.of(RequirementStatus.API_CASE_TESTING, RequirementStatus.BLOCKED)),
            Map.entry(RequirementStatus.API_CASE_TESTING,
                    EnumSet.of(RequirementStatus.REPORT_GENERATING, RequirementStatus.BLOCKED)),
            Map.entry(RequirementStatus.BLOCKED,
                    EnumSet.of(RequirementStatus.CODE_GEN_REVIEWING, RequirementStatus.UNIT_TEST_VERIFYING,
                            RequirementStatus.API_CASE_TESTING, RequirementStatus.REPORT_GENERATING,
                            RequirementStatus.TERMINATED)),
            Map.entry(RequirementStatus.REPORT_GENERATING,
                    EnumSet.of(RequirementStatus.REPORT_PENDING_CONFIRM)),
            // 【打回新增 ③】⑧ 打回 RETEST_ALL / RETEST_STORY：退回 ⑤ 重跑（不再原地重写报告）
            Map.entry(RequirementStatus.REPORT_PENDING_CONFIRM,
                    EnumSet.of(RequirementStatus.COMPLETED, RequirementStatus.REPORT_GENERATING,
                            RequirementStatus.CODE_GEN_REVIEWING)),
            // 【打回新增 ④】⑫⑬ 退回且 rejectTo=BACK_TO_SPEC_GEN：唯一从终态出边
            // （投产守卫：已 RELEASED 的投产计划引用 → 409，在 ReleaseGuardService 校验）
            Map.entry(RequirementStatus.COMPLETED,
                    EnumSet.of(RequirementStatus.CODE_GEN_REVIEWING)),
            Map.entry(RequirementStatus.TERMINATED, EnumSet.noneOf(RequirementStatus.class)));

    private final RequirementRepository requirementRepository;
    private final AuditLogService auditLogService;
    private final ClaimGate claimGate;

    public StateMachineService(RequirementRepository requirementRepository,
                               AuditLogService auditLogService,
                               ClaimGate claimGate) {
        this.requirementRepository = requirementRepository;
        this.auditLogService = auditLogService;
        this.claimGate = claimGate;
    }

    public boolean canTransition(RequirementStatus from, RequirementStatus to) {
        return TRANSITIONS.getOrDefault(from, Set.of()).contains(to);
    }

    /**
     * ⑤ 代码生成+评审阶段衔接入口（模式A/B 共用，对齐 07 §3.3）。
     *
     * <p>需求处于「特性故事已确认」时经 {@link #transition} 推进至「代码生成评审中」；已处于该状态则幂等返回。
     * <b>不新增 RequirementStatus 枚举值</b>——双模式子态由 {@code CodeGenTask.status} 承载。</p>
     */
    public Requirement ensureCodeGenReviewing(Requirement requirement, Long actorId, String actorName) {
        if (requirement.getStatus() == RequirementStatus.FEATURE_STORY_CONFIRMED) {
            return transition(requirement, RequirementStatus.CODE_GEN_REVIEWING, actorId, actorName,
                    "AUTO_ADVANCE", "进入⑤代码生成+评审阶段");
        }
        return requirement;
    }

    /**
     * 状态流转（唯一入口）。守卫校验不通过抛 409。
     *
     * @param requirement 需求实体
     * @param to          目标状态
     * @param actorId     操作人 ID（AI 自动流转传 null）
     * @param actorName   操作人姓名（AI 自动流转传 "AI"）
     * @param action      审计动作
     * @param detail      审计明细
     */
    public synchronized Requirement transition(Requirement requirement, RequirementStatus to,
                                               Long actorId, String actorName, String action, Object detail) {
        RequirementStatus from = requirement.getStatus();
        if (!canTransition(from, to)) {
            throw BusinessException.conflict(
                    "非法状态流转：" + from.getLabel() + " → " + to.getLabel());
        }
        // 【T08】认领门禁：仅在「进入 8 阶段⑥ UNIT_TEST_VERIFY（UNIT_TEST_VERIFYING）」前校验，
        // 该需求所有涉及仓库任务 claimed=true 方放行（07 §18.5 / §16.7.2）；不影响其他 transition。
        if (to == RequirementStatus.UNIT_TEST_VERIFYING) {
            claimGate.assertClaimable(requirement.getId());
        }
        requirement.setStatus(to);
        requirement.setUpdatedAt(Instant.now());
        requirementRepository.save(requirement);
        auditLogService.log(requirement.getId(), actorId, actorName, action,
                from.name(), to.name(), detail);
        return requirement;
    }
}
