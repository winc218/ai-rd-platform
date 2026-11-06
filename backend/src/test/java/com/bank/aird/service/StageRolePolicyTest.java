package com.bank.aird.service;

import com.bank.aird.enums.BlockActionEnum;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RoleEnum;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 阶段-角色权限校验：4 卡点角色映射 + 阻断处置角色 + 平台管理员放行。
 */
class StageRolePolicyTest {

    private final StageRolePolicy policy = new StageRolePolicy();

    @Test
    void confirmRolesMatchFourGates() {
        // ① 需求评审 = 需求管理员
        assertTrue(policy.canConfirm(MergedStageEnum.REQUIREMENT_REVIEW, Set.of(RoleEnum.REQ_MANAGER.name())));
        assertFalse(policy.canConfirm(MergedStageEnum.REQUIREMENT_REVIEW, Set.of(RoleEnum.DEVELOPER.name())));
        // ③ 需规评审 = 开发人员
        assertTrue(policy.canConfirm(MergedStageEnum.SPEC_REVIEW, Set.of(RoleEnum.DEVELOPER.name())));
        assertFalse(policy.canConfirm(MergedStageEnum.SPEC_REVIEW, Set.of(RoleEnum.REQ_MANAGER.name())));
        // ④ 特性故事 = 需求管理员
        assertTrue(policy.canConfirm(MergedStageEnum.FEATURE_STORY, Set.of(RoleEnum.REQ_MANAGER.name())));
        assertFalse(policy.canConfirm(MergedStageEnum.FEATURE_STORY, Set.of(RoleEnum.QA.name())));
        // ⑧ 测试报告 = QA（V18 起：测试报告是否达标由测试方判定，开发不再具备确认权）
        assertTrue(policy.canConfirm(MergedStageEnum.TEST_REPORT, Set.of(RoleEnum.QA.name())));
        assertFalse(policy.canConfirm(MergedStageEnum.TEST_REPORT, Set.of(RoleEnum.DEVELOPER.name())));
        assertFalse(policy.canConfirm(MergedStageEnum.TEST_REPORT, Set.of(RoleEnum.REQ_MANAGER.name())));
    }

    @Test
    void platformAdminCanDoEverything() {
        for (MergedStageEnum stage : MergedStageEnum.values()) {
            if (stage.isConfirmGate()) {
                assertTrue(policy.canConfirm(stage, Set.of(RoleEnum.PLATFORM_ADMIN.name())));
            }
        }
        assertTrue(policy.canBlockAction(BlockActionEnum.TERMINATE, Set.of(RoleEnum.PLATFORM_ADMIN.name())));
    }

    @Test
    void blockActionRoles() {
        // 放行仅需求管理员
        assertTrue(policy.canBlockAction(BlockActionEnum.FORCE_PASS, Set.of(RoleEnum.REQ_MANAGER.name())));
        assertFalse(policy.canBlockAction(BlockActionEnum.FORCE_PASS, Set.of(RoleEnum.DEVELOPER.name())));
        // 重试：需求管理员/开发/QA
        assertTrue(policy.canBlockAction(BlockActionEnum.RETRY, Set.of(RoleEnum.QA.name())));
        // 终止仅需求管理员
        assertFalse(policy.canBlockAction(BlockActionEnum.TERMINATE, Set.of(RoleEnum.QA.name())));
    }

    @Test
    void featurePhaseRoles() {
        assertTrue(policy.canOperateFeaturePhase(Set.of(RoleEnum.REQ_MANAGER.name())));
        assertTrue(policy.canOperateFeaturePhase(Set.of(RoleEnum.QA.name())));
        assertFalse(policy.canOperateFeaturePhase(Set.of(RoleEnum.DEVELOPER.name())));
    }

    @Test
    void multiRoleUnion() {
        // 多角色并集：QA+DEVELOPER 可确认 ③
        assertTrue(policy.canConfirm(MergedStageEnum.SPEC_REVIEW,
                Set.of(RoleEnum.QA.name(), RoleEnum.DEVELOPER.name())));
    }
}
