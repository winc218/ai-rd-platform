package com.bank.aird.service.acceptance;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.acceptance.AcDeclaration;
import com.bank.aird.dto.acceptance.BasisInput;
import com.bank.aird.entity.AcceptanceBasis;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.BasisKind;
import com.bank.aird.repository.AcceptanceBasisRepository;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.AcService;
import com.bank.aird.support.AcceptanceFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 依据的写入路径校验（设计 §9 T-C 的 C1~C7）。<b>门禁开启上下文</b>。
 *
 * <p><b>C2/C3 是本类唯一有实质校验力的地方</b>：{@code factId} 是前端从选择器点出来的，
 * 不是人手打的，所以"不存在/不属于本需求"只可能是前端 bug 或构造请求，必须 400。
 * 而"挂载后记录消失"（{@code FACT_VANISHED}）不阻断、不报错，只呈现——
 * 两种输入、两种处理，混在一起就会把用户的正常展示挡掉。</p>
 */
@SpringBootTest(properties = "app.acceptance.gate.enabled=true")
@Transactional
class AcceptanceBasisAttachTest {

    @Autowired
    private AcService acService;
    @Autowired
    private AcBasisService acBasisService;
    @Autowired
    private AcceptanceCriteriaRepository acRepository;
    @Autowired
    private AcceptanceBasisRepository basisRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private TestReportIngestRepository reportIngestRepository;
    @Autowired
    private CodeGenVerifyRecordRepository verifyRecordRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;

    private Long operatorId;
    private Requirement requirement;
    private UserStory story;
    private AcceptanceCriteria ac;

    @BeforeEach
    void setUp() {
        operatorId = AcceptanceFixture.user(userRepository, "reqm").getId();
        requirement = AcceptanceFixture.requirement(requirementRepository, "attach");
        story = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "attach");
        // 验收前置：故事内 AC 全部已澄清
        ac = AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "a1");
        AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "a2");
    }

    private AcDeclaration manual(String statement) {
        return new AcDeclaration(List.of(new BasisInput("MANUAL", null, statement, null)), null);
    }

    private AcDeclaration report(Long factId) {
        return new AcDeclaration(List.of(new BasisInput("REPORT_INGEST", factId, null, null)), null);
    }

    @Test
    @DisplayName("C1 挂属于本需求的报告依据 → 成功，快照里含 receiptState，AC 变 C 态")
    void attachReportBasisOfOwnRequirement() {
        Long reportId = AcceptanceFixture.reportIngest(reportIngestRepository, requirement.getId(),
                TestReportIngest.ReceiptState.PASS);

        AcceptanceCriteria accepted = acService.accept(ac.getId(), operatorId, report(reportId));

        assertEquals(1, accepted.getAcceptRound());
        List<AcceptanceBasis> rows = basisRepository.findByAcIdOrderBySeqAsc(ac.getId());
        assertEquals(1, rows.size());
        AcceptanceBasis row = rows.get(0);
        assertEquals(BasisKind.REPORT_INGEST, row.getKind());
        assertEquals(reportId, row.getFactId());
        assertEquals(1, row.getAcceptRound(), "依据必须写死它服务的那一轮");
        assertEquals(1, row.getSeq());
        assertTrue(row.getFactVerdictJson().contains("PASS"),
                "挂载时必须把「当时的结论」写死一次，否则事后只剩最新值、变化不可发现；实际="
                        + row.getFactVerdictJson());
        assertFalse(row.getVoidedByUnaccept());

        Map<String, Object> vo = acService.toVO(ac);
        assertEquals("C_ACCEPTED_WITH_BASIS", vo.get("acceptanceState"));
        assertEquals(1, vo.get("basisCount"));
        assertEquals(1, acService.listBases(ac.getId(), false).size(),
                "依据明细走 /acs/{id}/bases（列表 VO 不内嵌依据）");
    }

    @Test
    @DisplayName("C2 报告不存在 → 400；报告不属于本需求 → 400")
    void reportFactMustExistAndBelongToRequirement() {
        BusinessException missing = assertThrows(BusinessException.class,
                () -> acService.accept(ac.getId(), operatorId, report(9_999_999_999_001L)));
        assertEquals(400, missing.getCode(), "事实记录不存在必须是 400（请求本身不完整），实际：" + missing.getMessage());

        Requirement other = AcceptanceFixture.requirement(requirementRepository, "other");
        Long foreignReport = AcceptanceFixture.reportIngest(reportIngestRepository, other.getId(),
                TestReportIngest.ReceiptState.PASS);
        BusinessException foreign = assertThrows(BusinessException.class,
                () -> acService.accept(ac.getId(), operatorId, report(foreignReport)));
        assertEquals(400, foreign.getCode(), "不属于本需求的报告必须 400，实际：" + foreign.getMessage());
        assertTrue(foreign.getMessage().contains("不属于本需求"), "文案必须说清是归属问题：" + foreign.getMessage());
    }

    @Test
    @DisplayName("C3 校验记录同样两条校验：不存在 → 400，归属经 code_gen_task.requirement_id → 400")
    void verifyRecordFactMustExistAndBelongToRequirement() {
        BusinessException missing = assertThrows(BusinessException.class,
                () -> acService.accept(ac.getId(), operatorId,
                        new AcDeclaration(List.of(new BasisInput("COMMIT_VERIFY", 9_999_999_999_002L, null, null)), null)));
        assertEquals(400, missing.getCode());

        Requirement other = AcceptanceFixture.requirement(requirementRepository, "other-verify");
        Long foreignRecord = AcceptanceFixture.verifyRecord(verifyRecordRepository, codeGenTaskRepository,
                other.getId(), true);
        BusinessException foreign = assertThrows(BusinessException.class,
                () -> acService.accept(ac.getId(), operatorId,
                        new AcDeclaration(List.of(new BasisInput("COMMIT_VERIFY", foreignRecord, null, null)), null)));
        assertEquals(400, foreign.getCode(), "校验记录归属不符必须 400，实际：" + foreign.getMessage());
    }

    @Test
    @DisplayName("C4 系统依据带 statement → 400；MANUAL 带 factId → 400")
    void factFieldsAndStatementAreMutuallyExclusive() {
        Long reportId = AcceptanceFixture.reportIngest(reportIngestRepository, requirement.getId(),
                TestReportIngest.ReceiptState.PASS);

        BusinessException systemWithStatement = assertThrows(BusinessException.class,
                () -> acService.accept(ac.getId(), operatorId, new AcDeclaration(
                        List.of(new BasisInput("REPORT_INGEST", reportId, "我认为这份报告够了", null)), null)));
        assertEquals(400, systemWithStatement.getCode());

        BusinessException manualWithFact = assertThrows(BusinessException.class,
                () -> acService.accept(ac.getId(), operatorId, new AcDeclaration(
                        List.of(new BasisInput("MANUAL", reportId, "人工声明", null)), null)));
        assertEquals(400, manualWithFact.getCode());

        BusinessException unknownKind = assertThrows(BusinessException.class,
                () -> acService.accept(ac.getId(), operatorId, new AcDeclaration(
                        List.of(new BasisInput("EVIDENCE_PACK", null, "x", null)), null)));
        assertEquals(400, unknownKind.getCode());
    }

    @Test
    @DisplayName("C5 MANUAL 的 statement 空白 → 400（且不得落库半条依据）")
    void manualStatementMustNotBeBlank() {
        BusinessException blank = assertThrows(BusinessException.class,
                () -> acService.accept(ac.getId(), operatorId, manual("   ")));
        assertEquals(400, blank.getCode());
        assertEquals(0L, basisRepository.countByAcId(ac.getId()), "校验失败的请求不得留下任何依据行");
    }

    @Test
    @DisplayName("C6 一次挂 2 条 → seq 连续、accept_round 相同、当前有效依据数 = 2")
    void twoBasesInOneRequestShareRoundAndGetConsecutiveSeq() {
        Long reportId = AcceptanceFixture.reportIngest(reportIngestRepository, requirement.getId(),
                TestReportIngest.ReceiptState.PASS);
        acService.accept(ac.getId(), operatorId, new AcDeclaration(List.of(
                new BasisInput("REPORT_INGEST", reportId, null, null),
                new BasisInput("MANUAL", null, "演示会现场逐条走查通过", "MTG-2026-11-26")), null));

        List<AcceptanceBasis> rows = basisRepository.findByAcIdOrderBySeqAsc(ac.getId());
        assertEquals(2, rows.size());
        assertEquals(1, rows.get(0).getSeq());
        assertEquals(2, rows.get(1).getSeq());
        assertEquals(rows.get(0).getAcceptRound(), rows.get(1).getAcceptRound());

        List<AcceptanceBasis> active = basisRepository
                .findByAcIdAndAcceptRoundAndVoidedByUnacceptFalseOrderBySeqAsc(ac.getId(), 1);
        assertEquals(2, active.size(), "当前轮有效依据必须是 2 条");
    }

    @Test
    @DisplayName("C7 未验收的 AC 调补挂 → 409（当前状态不允许这个动作）")
    void appendBasisRejectedWhenAcNotAccepted() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> acService.appendBasis(ac.getId(), operatorId,
                        List.of(new BasisInput("MANUAL", null, "手工补一条", null))));
        assertEquals(409, e.getCode(), "未验收的 AC 没有依据可挂，必须是 409 而不是 400；实际：" + e.getMessage());
        assertEquals(0L, basisRepository.countByAcId(ac.getId()));
    }

    @Test
    @DisplayName("C7b 补挂在已验收（GATE_ON）的 AC 上成功，追加到当前轮")
    void appendBasisOnAcceptedAcGoesToCurrentRound() {
        acService.accept(ac.getId(), operatorId, manual("第一次验收的依据"));
        acService.appendBasis(ac.getId(), operatorId,
                List.of(new BasisInput("MANUAL", null, "补挂一条", null)));

        List<AcceptanceBasis> rows = basisRepository.findByAcIdOrderBySeqAsc(ac.getId());
        assertEquals(2, rows.size());
        rows.forEach(row -> assertEquals(1, row.getAcceptRound(), "补挂必须落在当前轮（不新开一轮）"));
        assertNotNull(rows.get(1).getRecordedAt());
    }
}
