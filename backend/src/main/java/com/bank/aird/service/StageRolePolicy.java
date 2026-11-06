package com.bank.aird.service;

import com.bank.aird.enums.BlockActionEnum;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RoleEnum;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;

/**
 * 阶段→角色权限映射单一来源（可由系统参数覆盖，当前为内置默认）。
 *
 * <p>4 个人工确认卡点：①需求评审=REQ_MANAGER、③需规评审=DEVELOPER、
 * ④特性故事=REQ_MANAGER、⑧测试报告=QA；
 * 阻断处置：放行=REQ_MANAGER、重试=REQ_MANAGER/DEVELOPER/QA、终止=REQ_MANAGER；
 * 特性级：提测/UAT=REQ_MANAGER/QA。</p>
 */
@Service
public class StageRolePolicy {

    /** 卡点确认角色（单角色）。 */
    public RoleEnum confirmRoleOf(MergedStageEnum stage) {
        return stage.getConfirmRole();
    }

    /** 阻断处置可执行角色集合。 */
    public Set<RoleEnum> blockActionRoles(BlockActionEnum action) {
        return switch (action) {
            case FORCE_PASS -> Set.of(RoleEnum.REQ_MANAGER);
            case RETRY -> Set.of(RoleEnum.REQ_MANAGER, RoleEnum.DEVELOPER, RoleEnum.QA);
            case TERMINATE -> Set.of(RoleEnum.REQ_MANAGER);
        };
    }

    /** 特性级 12/13 阶段可执行角色（提测 / UAT 完成）。 */
    public Set<RoleEnum> featurePhaseRoles() {
        return Set.of(RoleEnum.REQ_MANAGER, RoleEnum.QA);
    }

    /**
     * 该阶段打回后的「重做方」角色集合（决定 {@code STAGE_REWORK} 待办落给谁）。
     *
     * <p>这是 P0-2「待办错挂给打回人」的修复点：打回后待办不再回给打回人，
     * 而是按本方法的角色集合实时聚合（{@code TodoService} 不落待办表）。</p>
     *
     * <ul>
     *   <li>① 需求评审 → 业务提出人 + 需求管理员（补材料后 resubmit）</li>
     *   <li>③ 需规评审 → 需求管理员（需规的主责方）</li>
     *   <li>④ 特性故事 → 需求管理员</li>
     *   <li>⑧ 测试报告（退回 ⑤ 重跑）→ 开发人员 + QA</li>
     * </ul>
     */
    public Set<RoleEnum> redoOwnerRoles(MergedStageEnum stage) {
        if (stage == null) {
            return Set.of(RoleEnum.REQ_MANAGER);
        }
        return switch (stage) {
            case REQUIREMENT_REVIEW -> Set.of(RoleEnum.REQ_MANAGER, RoleEnum.BUSINESS_OWNER);
            case SPEC_GENERATE, SPEC_REVIEW -> Set.of(RoleEnum.REQ_MANAGER);
            case FEATURE_STORY -> Set.of(RoleEnum.REQ_MANAGER);
            case CODE_GEN_REVIEW, UNIT_TEST_VERIFY, API_CASE_TEST, TEST_REPORT ->
                    Set.of(RoleEnum.DEVELOPER, RoleEnum.QA);
        };
    }

    /** 校验是否为该阶段的重做方（平台管理员放行）。 */
    public boolean isRedoOwner(MergedStageEnum stage, Set<String> userRoleCodes) {
        if (userRoleCodes.contains(RoleEnum.PLATFORM_ADMIN.name())) {
            return true;
        }
        List<String> allowed = redoOwnerRoles(stage).stream().map(Enum::name).toList();
        return userRoleCodes.stream().anyMatch(allowed::contains);
    }

    /**
     * 校验用户主角色/角色集合是否满足卡点确认要求。
     * 平台管理员（PLATFORM_ADMIN）拥有一切权限。
     */
    public boolean canConfirm(MergedStageEnum stage, Set<String> userRoleCodes) {
        if (userRoleCodes.contains(RoleEnum.PLATFORM_ADMIN.name())) {
            return true;
        }
        RoleEnum required = stage.getConfirmRole();
        return required != null && userRoleCodes.contains(required.name());
    }

    /** 校验阻断处置权限。 */
    public boolean canBlockAction(BlockActionEnum action, Set<String> userRoleCodes) {
        if (userRoleCodes.contains(RoleEnum.PLATFORM_ADMIN.name())) {
            return true;
        }
        List<String> allowed = blockActionRoles(action).stream().map(Enum::name).toList();
        return userRoleCodes.stream().anyMatch(allowed::contains);
    }

    /** 校验特性级阶段操作权限（提测/UAT）。 */
    public boolean canOperateFeaturePhase(Set<String> userRoleCodes) {
        if (userRoleCodes.contains(RoleEnum.PLATFORM_ADMIN.name())) {
            return true;
        }
        List<String> allowed = featurePhaseRoles().stream().map(Enum::name).toList();
        return userRoleCodes.stream().anyMatch(allowed::contains);
    }

    /**
     * 模式B 本地代码生成确认卡点（{@code LOCAL_CODE_GEN_CONFIRM}）可执行角色。
     *
     * <p>默认 {@code DEVELOPER} + {@code REQ_MANAGER}（可系统参数覆盖，对齐 07 §3.3 / §4.4）。</p>
     */
    public Set<RoleEnum> localCodeGenConfirmRoles() {
        return Set.of(RoleEnum.DEVELOPER, RoleEnum.REQ_MANAGER);
    }

    /** 校验模式B 本地代码生成放行权限（唯一放行依据为 GitLab 回查通过，此校验仅控角色）。 */
    public boolean canLocalCodeGenConfirm(Set<String> userRoleCodes) {
        if (userRoleCodes.contains(RoleEnum.PLATFORM_ADMIN.name())) {
            return true;
        }
        List<String> allowed = localCodeGenConfirmRoles().stream().map(Enum::name).toList();
        return userRoleCodes.stream().anyMatch(allowed::contains);
    }

    /**
     * 卡点⑥ 代码评审 approve 认领（{@code CODE_REVIEW_APPROVE}）可执行角色。
     *
     * <p>该卡点<b>非人工按钮触发</b>：由平台回查感知牵头人在 GitLab 的 approve 后内部调用
     * {@code confirm()}。角色维度默认放行<b>牵头人本人在平台侧的角色</b>（DEVELOPER / REQ_MANAGER），
     * 平台管理员可代操作；**"approve 人 = 牵头人本人"的强校验由归属校验承担**（{@code 07} §18.7 / #57=A）。</p>
     */
    public Set<RoleEnum> codeReviewApproveRoles() {
        return Set.of(RoleEnum.DEVELOPER, RoleEnum.REQ_MANAGER);
    }

    /** 校验卡点⑥ 代码评审 approve 认领可执行角色（默认=牵头人本人角色范围；管理员代操作可配留痕）。 */
    public boolean canCodeReviewApprove(Set<String> userRoleCodes) {
        if (userRoleCodes.contains(RoleEnum.PLATFORM_ADMIN.name())) {
            return true;
        }
        List<String> allowed = codeReviewApproveRoles().stream().map(Enum::name).toList();
        return userRoleCodes.stream().anyMatch(allowed::contains);
    }
}
