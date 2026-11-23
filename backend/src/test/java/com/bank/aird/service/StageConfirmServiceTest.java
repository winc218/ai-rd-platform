package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.entity.User;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 4 个人工确认卡点：角色不符 403；非待确认状态 409（未确认不能推进）；
 * 确认后 StageApproval 留痕（操作人/角色/时间）；⑧ 确认后需求进入已完成终态。
 */
@SpringBootTest
@Transactional
class StageConfirmServiceTest {

    @Autowired
    private StageConfirmService stageConfirmService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private StageApprovalRepository stageApprovalRepository;
    @Autowired
    private UserRepository userRepository;

    private Requirement requirementOf(RequirementStatus status) {
        return requirementRepository.findAll().stream()
                .filter(r -> r.getStatus() == status)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("演示数据缺少状态 " + status + " 的需求"));
    }

    private User user(String username) {
        return userRepository.findByUsername(username).orElseThrow();
    }

    private BusinessException assertThrowsWithCode(int code, org.junit.jupiter.api.function.Executable ex) {
        BusinessException e = assertThrows(BusinessException.class, ex);
        assertEquals(code, e.getCode(), "错误码应为 " + code + "，实际消息：" + e.getMessage());
        return e;
    }

    @Test
    void confirmWithWrongRoleReturns403() {
        // ①需求评审=需求管理员；开发人员确认 → 403
        Requirement req = requirementOf(RequirementStatus.PENDING_REVIEW);
        assertThrowsWithCode(403, () ->
                stageConfirmService.confirm(req.getId(), "REQ_REVIEW", user("dev"), "越权确认"));
        // ③需规评审=开发人员；需求管理员确认 → 403
        Requirement specReq = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        assertThrowsWithCode(403, () ->
                stageConfirmService.confirm(specReq.getId(), "SPEC_REVIEW", user("reqm"), "越权确认"));
        // ④特性故事=需求管理员；QA 确认 → 403
        Requirement fsReq = requirementOf(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM);
        assertThrowsWithCode(403, () ->
                stageConfirmService.confirm(fsReq.getId(), "FEATURE_STORY", user("qa"), "越权确认"));
        // ⑧测试报告=QA（V18 起）；需求管理员确认 → 403
        Requirement reportReq = requirementOf(RequirementStatus.REPORT_PENDING_CONFIRM);
        assertThrowsWithCode(403, () ->
                stageConfirmService.confirm(reportReq.getId(), "TEST_REPORT", user("reqm"), "越权确认"));
        // ⑧ 开发人员的确认权已收回 → 403
        Requirement reportReq2 = requirementOf(RequirementStatus.REPORT_PENDING_CONFIRM);
        assertThrowsWithCode(403, () ->
                stageConfirmService.confirm(reportReq2.getId(), "TEST_REPORT", user("dev"), "越权确认"));
    }

    @Test
    void confirmWhenNotWaitingReturns409() {
        // 已完成需求不在待确认状态 → 409（未确认不能推进/重复确认不可）
        Requirement done = requirementOf(RequirementStatus.COMPLETED);
        assertThrowsWithCode(409, () ->
                stageConfirmService.confirm(done.getId(), "REQ_REVIEW", user("reqm"), null));
        assertThrowsWithCode(409, () ->
                stageConfirmService.confirm(done.getId(), "TEST_REPORT", user("qa"), null));
    }

    @Test
    void confirmSuccessAdvancesAndLeavesApprovalTrace() {
        Requirement req = requirementOf(RequirementStatus.PENDING_REVIEW);
        User reqm = user("reqm");
        Requirement saved = stageConfirmService.confirm(req.getId(), "REQ_REVIEW", reqm, "同意通过");
        // 未确认前卡在 PENDING_REVIEW；确认后必须离开该状态（状态机推进）
        assertNotEquals(RequirementStatus.PENDING_REVIEW, saved.getStatus());
        // 留痕：StageApproval 记录操作人/角色/时间
        StageApproval approval = stageApprovalRepository
                .findTopByRequirementIdAndStageAndActionOrderByOperateTimeDescIdDesc(
                        req.getId(), "REQUIREMENT_REVIEW", StageAction.APPROVE)
                .orElseThrow(() -> new AssertionError("缺少 StageApproval 留痕"));
        assertEquals(reqm.getId(), approval.getOperatorId());
        assertEquals(reqm.getName(), approval.getOperatorName());
        assertNotNull(approval.getOperatorRole(), "留痕必须含操作人角色");
        assertNotNull(approval.getOperateTime(), "留痕必须含操作时间");
        assertEquals("同意通过", approval.getComment());
    }

    @Test
    void testReportConfirmCompletesWholeFlow() {
        Requirement req = requirementOf(RequirementStatus.REPORT_PENDING_CONFIRM);
        Requirement saved = stageConfirmService.confirm(req.getId(), "TEST_REPORT", user("qa"), null);
        // ⑧ 确认 = 8 阶段全流程完成（终态）
        assertEquals(RequirementStatus.COMPLETED, saved.getStatus());
        assertTrue(saved.getStatus().isTerminal());
    }

    @Test
    void rejectWithoutReasonReturns400() {
        Requirement req = requirementOf(RequirementStatus.PENDING_REVIEW);
        assertThrowsWithCode(400, () ->
                stageConfirmService.reject(req.getId(), "REQ_REVIEW", user("reqm"), "  "));
    }

    @Test
    void illegalStageKeyReturns400() {
        Requirement req = requirementOf(RequirementStatus.PENDING_REVIEW);
        assertThrowsWithCode(400, () ->
                stageConfirmService.confirm(req.getId(), "HACK_STAGE", user("reqm"), null));
    }
}
