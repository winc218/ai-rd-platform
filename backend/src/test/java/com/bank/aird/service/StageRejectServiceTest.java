package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SpecDocument;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.entity.StageBlockRecord;
import com.bank.aird.entity.User;
import com.bank.aird.enums.EscalationLevel;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.GenerationState;
import com.bank.aird.enums.RejectTarget;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.SpecDocumentRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.StageBlockRecordRepository;
import com.bank.aird.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 打回核心（P0-1 / P1-1）行为固化：
 * 去向矩阵与参数校验、连续打回阈值与升级、转人工编辑不发生成、退回上一节点的落点。
 *
 * <p>测试跑在 {@code app.generation.dispatch=SYNC}（见 application-test.yml），
 * 因此打回后的重生成在调用方事务内<b>内联</b>完成，「打回 → 生成 → 回到待确认」可在一个用例内断言到底。</p>
 */
@SpringBootTest
@Transactional
class StageRejectServiceTest {

    @Autowired
    private StageRejectService stageRejectService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private StageApprovalRepository stageApprovalRepository;
    @Autowired
    private GenerationTaskRepository generationTaskRepository;
    @Autowired
    private SpecDocumentRepository specDocumentRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private StageBlockRecordRepository stageBlockRecordRepository;


    private User user(String username) {
        return userRepository.findByUsername(username).orElseThrow();
    }

    private Requirement requirementOf(RequirementStatus status) {
        return requirementRepository.findAll().stream()
                .filter(r -> r.getStatus() == status)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("演示数据缺少状态 " + status + " 的需求"));
    }

    private BusinessException assertThrowsWithCode(int code, org.junit.jupiter.api.function.Executable ex) {
        BusinessException e = assertThrows(BusinessException.class, ex);
        assertEquals(code, e.getCode(), "错误码应为 " + code + "，实际消息：" + e.getMessage());
        return e;
    }

    private int latestSpecVersion(Long requirementId) {
        return specDocumentRepository.findTopByRequirementIdOrderByVersionDesc(requirementId)
                .map(SpecDocument::getVersion).orElse(0);
    }

    // ---------- 入参与去向校验 ----------

    @Test
    void rejectWithoutReasonReturns400() {
        Requirement req = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        assertThrowsWithCode(400, () ->
                stageRejectService.reject(req.getId(), "SPEC_REVIEW", user("dev"), "  ", null, null, null));
    }

    @Test
    void rejectWithIllegalTargetReturns400() {
        // ⑦ 提测阶段没有 RETEST_ALL 这个去向（⑧ 才允许全链重跑）
        Requirement fsReq = requirementOf(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM);
        BusinessException e = assertThrowsWithCode(400, () ->
                stageRejectService.reject(fsReq.getId(), "FEATURE_STORY", user("reqm"), "越界去向",
                        RejectTarget.RETEST_ALL, null, null));
        assertTrue(e.getMessage().contains("RETEST_ALL"), "错误信息应指明非法去向：" + e.getMessage());
    }

    @Test
    void retestStoryWithoutStoryIdsReturns400() {
        Requirement reportReq = requirementOf(RequirementStatus.REPORT_PENDING_CONFIRM);
        assertThrowsWithCode(400, () ->
                stageRejectService.reject(reportReq.getId(), "TEST_REPORT", user("qa"), "指定故事返工",
                        RejectTarget.RETEST_STORY, null, List.of()));
    }

    @Test
    void rejectWhenNotAtGateReturns409() {
        // 已完成需求不在任何待确认卡点 → 409（打回只在待确认时可用）
        Requirement done = requirementOf(RequirementStatus.COMPLETED);
        assertThrowsWithCode(409, () ->
                stageRejectService.reject(done.getId(), "TEST_REPORT", user("qa"), "已完成还打回",
                        RejectTarget.RETEST_ALL, null, null));
    }

    @Test
    void rejectByWrongRoleReturns403() {
        // ③ 需规评审的确认/打回角色是开发人员；QA 打回 → 403
        Requirement specReq = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        assertThrowsWithCode(403, () ->
                stageRejectService.reject(specReq.getId(), "SPEC_REVIEW", user("qa"), "越权打回",
                        RejectTarget.REGENERATE, null, null));
    }

    // ---------- ③ 重生成 ----------

    @Test
    void regenerateBumpsSpecVersionAndWritesTask() {
        Requirement req = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        int versionBefore = latestSpecVersion(req.getId());

        StageRejectService.RejectResult result = stageRejectService.rejectDetailed(req.getId(), "SPEC_REVIEW",
                user("dev"), "需规缺少异常分支处理", RejectTarget.REGENERATE, null, null);

        // 留痕
        StageApproval record = result.record();
        assertEquals(StageAction.REJECT, record.getAction());
        assertEquals(RejectTarget.REGENERATE, record.getRejectTarget());
        assertEquals(1, result.rejectSeq());
        assertEquals(EscalationLevel.NONE, result.escalationLevel());
        assertNotNull(record.getGenerationTaskId(), "打回记录应互指生成任务");

        // 生成任务闭环（SYNC：返回时已结束）
        GenerationTask task = generationTaskRepository.findById(record.getGenerationTaskId()).orElseThrow();
        assertEquals(GenerationState.SUCCESS, task.getState());
        assertEquals(versionBefore + 1, task.getVersionTo());
        assertNotNull(task.getStartedAt(), "RUNNING 阶段应记录开始时间");
        assertNotNull(task.getFinishedAt(), "结束应记录完成时间");

        // 产物版本 +1，且正文包含「本次修订说明」
        SpecDocument latest = specDocumentRepository
                .findTopByRequirementIdOrderByVersionDesc(req.getId()).orElseThrow();
        assertEquals(versionBefore + 1, latest.getVersion());
        assertEquals(record.getGenerationTaskId(), latest.getGenerationTaskId());
        assertTrue(latest.getContentMarkdown().contains("本次修订说明"), "需规正文应追加修订说明章节");

        // 生成完成后回到待评审（不是停在生成中）
        assertEquals(RequirementStatus.SPEC_PENDING_REVIEW, result.requirement().getStatus());
    }

    // ---------- 连续打回阈值 ----------

    @Test
    void consecutiveRejectsEscalateAndBlockRegenerateOnFourthRound() {
        Requirement req = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        User dev = user("dev");

        StageRejectService.RejectResult first = stageRejectService.rejectDetailed(req.getId(), "SPEC_REVIEW",
                dev, "第1次", RejectTarget.REGENERATE, null, null);
        assertEquals(1, first.rejectSeq());
        assertEquals(EscalationLevel.NONE, first.escalationLevel());

        StageRejectService.RejectResult second = stageRejectService.rejectDetailed(req.getId(), "SPEC_REVIEW",
                dev, "第2次", RejectTarget.REGENERATE, null, null);
        assertEquals(2, second.rejectSeq());
        assertEquals(EscalationLevel.WARN, second.escalationLevel(), "第 2 次起应升级为 WARN");

        StageRejectService.RejectResult third = stageRejectService.rejectDetailed(req.getId(), "SPEC_REVIEW",
                dev, "第3次", RejectTarget.REGENERATE, null, null);
        assertEquals(3, third.rejectSeq());
        assertEquals(EscalationLevel.WARN, third.escalationLevel());

        // 第 4 次自动重生成被拒：409，且提示只能走人工出口
        BusinessException blocked = assertThrowsWithCode(409, () ->
                stageRejectService.reject(req.getId(), "SPEC_REVIEW", dev, "第4次",
                        RejectTarget.REGENERATE, null, null));
        assertTrue(blocked.getMessage().contains("转人工编辑"), "应引导到人工出口：" + blocked.getMessage());

        // 人工出口仍然可用：转人工编辑 → 状态不动、不建生成任务
        StageRejectService.RejectResult manual = stageRejectService.rejectDetailed(req.getId(), "SPEC_REVIEW",
                dev, "第4次转人工", RejectTarget.MANUAL_EDIT, null, null);
        assertEquals(EscalationLevel.FORCED_MANUAL, manual.escalationLevel());
        assertNull(manual.task(), "转人工编辑不应创建生成任务");
        assertEquals(RequirementStatus.SPEC_PENDING_REVIEW, manual.requirement().getStatus(),
                "转人工编辑不改需求状态");
    }

    @Test
    void approveResetsConsecutiveRejectCounter() {
        Requirement req = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        User dev = user("dev");
        stageRejectService.reject(req.getId(), "SPEC_REVIEW", dev, "第1次", RejectTarget.MANUAL_EDIT, null, null);
        assertEquals(1, stageRejectService.consecutiveRejects(req.getId(), "SPEC_REVIEW"));

        // 手工写一条 APPROVE 留痕，模拟「打回后通过」→ 计数清零
        StageApproval approve = new StageApproval();
        approve.setId(900000000000001L);
        approve.setRequirementId(req.getId());
        approve.setStage("SPEC_REVIEW");
        approve.setAction(StageAction.APPROVE);
        approve.setOperateTime(java.time.Instant.now().plusSeconds(1));
        approve.setComment("打回整改后通过");
        stageApprovalRepository.save(approve);

        assertEquals(0, stageRejectService.consecutiveRejects(req.getId(), "SPEC_REVIEW"),
                "APPROVE 之后连续打回计数应清零");
    }

    // ---------- 退回上一节点的落点（产品决策） ----------

    @Test
    void backToPrevFromSpecGoesToSupplementing() {
        Requirement req = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        StageRejectService.RejectResult result = stageRejectService.rejectDetailed(req.getId(), "SPEC_REVIEW",
                user("dev"), "退回业务补充材料", RejectTarget.BACK_TO_PREV, null, null);

        // 产品决策：③「退回上一节点」= 退回 ① 需求补充材料（SUPPLEMENTING），不是退回②重生成
        assertEquals(RequirementStatus.SUPPLEMENTING, result.requirement().getStatus());
        assertEquals("REQUIREMENT_REVIEW", result.record().getTargetStage());
        assertNull(result.task(), "退回上一节点不触发 AI 重生成");
        // 待办落给目标阶段（①）的重做方：业务提出人 + 需求管理员
        assertTrue(result.redoOwnerRoles().contains("BUSINESS_OWNER"), result.redoOwnerRoles().toString());
        assertTrue(result.redoOwnerRoles().contains("REQ_MANAGER"), result.redoOwnerRoles().toString());
    }

    @Test
    void backToPrevFromFeatureStoryGoesToSpecReview() {
        Requirement req = requirementOf(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM);
        StageRejectService.RejectResult result = stageRejectService.rejectDetailed(req.getId(), "FEATURE_STORY",
                user("reqm"), "需规口径不清，退回需规评审", RejectTarget.BACK_TO_PREV, null, null);

        assertEquals(RequirementStatus.SPEC_PENDING_REVIEW, result.requirement().getStatus());
        assertEquals("SPEC_REVIEW", result.record().getTargetStage());
        assertNull(result.task());
    }

    // ---------- ⑧ 重跑 ----------

    @Test
    void retestAllBlocksAtApiStageWhenNoApiReport() {
        Requirement req = requirementOf(RequirementStatus.REPORT_PENDING_CONFIRM);

        // ⑦ 降级后它只剩一个门禁项：有没有可判定的接口用例执行结果。演示库没有任何
        // test_report_ingest 行 → 重跑在 ⑦ 判 NOT_VERIFIED / API_REPORT_MISSING → 阻断。
        // 改动前这里断言「重跑后回到 ⑧ 待确认」，那要求平台在没有 ⑦ 证据时也放行。
        // 调用前后各数一次 stage=⑦ 的阻断记录，断言「0 → 1」：只断言「存在一条」分不清是
        // 拒绝路径挡的还是轮末（AutoLoopOrchestrator）挡的，两者 reason 拼的是同一段 detail。
        assertEquals(0, apiCaseBlockCount(req.getId()), "前置：此刻不应已有 ⑦ 阻断记录");
        assertThrows(IllegalStateException.class, () ->
                stageRejectService.rejectDetailed(req.getId(), "TEST_REPORT",
                        user("qa"), "报告不可信，全链重跑", RejectTarget.RETEST_ALL, null, null));
        // 不断言异常文案含「阻断」：文案断言既脆又与下面的 BLOCKED 状态重复。

        assertEquals(1, apiCaseBlockCount(req.getId()), "阻断记录应恰好新增 1 条");
        assertEquals(RequirementStatus.BLOCKED,
                requirementRepository.findById(req.getId()).orElseThrow().getStatus(),
                "⑦ 未判定 → 需求被阻断，不再自动回到 ⑧");

        // 断言落到「哪一步挡的、为什么挡」：只断言阻断的话，换成任何别的阻断原因也会绿
        StageBlockRecord block = apiCaseBlockOf(req.getId());
        assertNotNull(block, "应留下 stage=⑦ 的阻断记录");
        assertEquals(MergedStageEnum.API_CASE_TEST, block.getStage());
        assertTrue(block.getReason().contains("未收到 ⑦"), "阻断原因要说明缺的是 ⑦ 报告：" + block.getReason());
        assertTrue(block.getReason().contains("补交"), "还要给出可操作的下一步：" + block.getReason());
    }

    /** 该需求当前 stage=⑦ 的阻断记录条数（用于「调用前后 0 → 1」的计数断言）。 */
    private int apiCaseBlockCount(Long requirementId) {
        return (int) stageBlockRecordRepository.findAll().stream()
                .filter(b -> requirementId.equals(b.getRequirementId()))
                .filter(b -> b.getStage() == MergedStageEnum.API_CASE_TEST)
                .count();
    }

    /** 取该需求最近一条 ⑦ 阶段的阻断记录。 */
    private StageBlockRecord apiCaseBlockOf(Long requirementId) {
        return stageBlockRecordRepository.findAll().stream()
                .filter(b -> requirementId.equals(b.getRequirementId()))
                .filter(b -> b.getStage() == MergedStageEnum.API_CASE_TEST)
                .max(java.util.Comparator.comparing(StageBlockRecord::getId))
                .orElse(null);
    }
}
