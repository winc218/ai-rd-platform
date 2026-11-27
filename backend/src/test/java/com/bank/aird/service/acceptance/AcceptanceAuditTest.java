package com.bank.aird.service.acceptance;

import com.bank.aird.dto.acceptance.AcDeclaration;
import com.bank.aird.dto.acceptance.BasisInput;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.entity.UserStory;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.AuditLogRepository;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 四个核验动作的审计（设计 §9 T-E 的 E1~E3）。<b>门禁开启上下文</b>。
 *
 * <p><b>为什么审计只在核验开启时写</b>：关闭态的 {@code accept/unaccept} 必须与升级前逐字一致
 * （lead 裁决 B 的零漂移）。四个 {@code AC_*} 动作都是"核验"动作——机制没启用时它们并不存在。
 * 因此在默认（关闭）上下文里，验收不会新增任何审计行。</p>
 *
 * <p><b>为什么断言按"我自己造的需求"圈范围</b>：共享内存库里有种子与其他用例留下的审计行，
 * 全表 COUNT 永远不成立（设计 §9.1 约束 1）。</p>
 */
@SpringBootTest(properties = "app.acceptance.gate.enabled=true")
@Transactional
class AcceptanceAuditTest {

    @Autowired
    private AcService acService;
    @Autowired
    private AcceptanceCriteriaRepository acRepository;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private TestReportIngestRepository reportIngestRepository;

    private Long operatorId;
    private Requirement requirement;
    private AcceptanceCriteria ac;
    private AcceptanceCriteria secondAc;

    @BeforeEach
    void setUp() {
        operatorId = AcceptanceFixture.user(userRepository, "reqm").getId();
        requirement = AcceptanceFixture.requirement(requirementRepository, "audit");
        UserStory story = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "audit");
        ac = AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "audit-1");
        secondAc = AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "audit-2");
    }

    private List<AuditLog> auditsOf(String action) {
        return auditLogRepository.findAll().stream()
                .filter(log -> requirement.getId().equals(log.getRequirementId()))
                .filter(log -> action.equals(log.getAction()))
                .toList();
    }

    @Test
    @DisplayName("E1 挂依据验收 → 恰好 1 条 AC_ACCEPT，detail 含依据条数与两类计数")
    void acceptWritesSingleAuditWithBasisCounts() {
        Long reportId = AcceptanceFixture.reportIngest(reportIngestRepository, requirement.getId(),
                TestReportIngest.ReceiptState.PASS);
        acService.accept(ac.getId(), operatorId, new AcDeclaration(List.of(
                new BasisInput("REPORT_INGEST", reportId, null, null),
                new BasisInput("MANUAL", null, "演示会现场走查通过", null)), null));

        List<AuditLog> rows = auditsOf("AC_ACCEPT");
        assertEquals(1, rows.size(), "一次验收恰好一条 AC_ACCEPT，不多不少；实际 " + rows.size() + " 条");
        String detail = rows.get(0).getDetailJson();
        assertNotNull(detail);
        assertTrue(detail.contains("\"basisCount\":2"), "detail 必须写依据条数，实际：" + detail);
        assertTrue(detail.contains("\"factualBasisCount\":1"), "两类计数必须分开，实际：" + detail);
        assertTrue(detail.contains("\"manualBasisCount\":1"), "两类计数必须分开，实际：" + detail);
        assertTrue(detail.contains("\"acceptRound\":1"), "detail 必须写轮次，实际：" + detail);
        assertEquals(operatorId, rows.get(0).getActorId());
    }

    @Test
    @DisplayName("E2/E3 四个动作各 1 条：AC_ACCEPT / AC_UNACCEPT / AC_EXEMPT / AC_BASIS_APPEND")
    void fourActionsEachWriteExactlyOneAudit() {
        acService.accept(ac.getId(), operatorId, new AcDeclaration(
                List.of(new BasisInput("MANUAL", null, "第一条人工依据", null)), null));
        acService.unaccept(ac.getId(), operatorId);
        acService.accept(ac.getId(), operatorId,
                new AcDeclaration(null, new AcDeclaration.ExemptInput("本条为文案类验收条件，无独立产物可指")));
        acService.appendBasis(ac.getId(), operatorId,
                List.of(new BasisInput("MANUAL", null, "补挂一条", null)));

        assertEquals(1, auditsOf("AC_ACCEPT").size(), "AC_ACCEPT 必须恰好 1 条");
        assertEquals(1, auditsOf("AC_UNACCEPT").size(), "AC_UNACCEPT 必须恰好 1 条");
        assertEquals(1, auditsOf("AC_EXEMPT").size(), "AC_EXEMPT 必须恰好 1 条");
        assertEquals(1, auditsOf("AC_BASIS_APPEND").size(), "AC_BASIS_APPEND 必须恰好 1 条");

        String unacceptDetail = auditsOf("AC_UNACCEPT").get(0).getDetailJson();
        assertTrue(unacceptDetail.contains("voidedBasisCount"),
                "撤销的 detail 必须写作废了哪几条依据，实际：" + unacceptDetail);
        assertTrue(unacceptDetail.contains("\"voidedBasisCount\":1"),
                "第 1 轮挂了 1 条，撤销时应作废 1 条，实际：" + unacceptDetail);
    }

    @Test
    @DisplayName("E3b 免证验收不写 AC_ACCEPT（四动作互斥，不是叠加）")
    void exemptAcceptDoesNotAlsoWriteAcceptAudit() {
        acService.accept(secondAc.getId(), operatorId,
                new AcDeclaration(null, new AcDeclaration.ExemptInput("本条为文案类验收条件")));
        assertEquals(0, auditsOf("AC_ACCEPT").size(),
                "免证验收只写 AC_EXEMPT：若同时写 AC_ACCEPT，「验收了几次」这个数会翻倍");
        assertEquals(1, auditsOf("AC_EXEMPT").size());
    }
}
