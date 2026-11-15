package com.bank.aird.service;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端到端地钉住「上传的报告 → 聚合 → ⑥⑦ 门禁」这条链（真 Spring 上下文 + 真 H2）。
 *
 * <p><b>为什么不能只用 mock 版判据</b>：{@code CoverageAggregatorReportPriorityTest} 里
 * 仓储是 mock 的，它只能证明「代码按我以为的方式调用了仓储」。派生查询名拼错、
 * 枚举列映射失败、迁移建表少一列——这几类错在 mock 里永远是绿的，只有真库才会炸。
 * 本类补的就是这一段：{@code test_report_ingest} 真实落库后，聚合与门禁读到的必须是同一份数。</p>
 */
@SpringBootTest
@Transactional
class ReportIngestGateIntegrationTest {

    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private TestReportIngestRepository ingestRepository;
    @Autowired
    private CoverageAggregator coverageAggregator;
    @Autowired
    private StageGate stageGate;
    @Autowired
    private IdGenerator idGenerator;

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-INGEST-" + r.getId());
        r.setTitle("报告接收集成判据");
        r.setStatus(com.bank.aird.enums.RequirementStatus.SPEC_PENDING_REVIEW);
        return requirementRepository.save(r);
    }

    private void report(Long requirementId, TestReportIngest.Ownership ownership,
                        Double line, Double branch, Integer cases, Integer failures, Double passRate) {
        TestReportIngest row = new TestReportIngest();
        row.setId(idGenerator.nextId());
        row.setRequirementId(requirementId);
        row.setStage(MergedStageEnum.UNIT_TEST_VERIFY);
        row.setOwnership(ownership);
        row.setReceiptState(ownership == TestReportIngest.Ownership.VERIFIED
                ? TestReportIngest.ReceiptState.PASS : TestReportIngest.ReceiptState.NOT_VERIFIED);
        row.setLineCoverage(line);
        row.setBranchCoverage(branch);
        row.setCaseCount(cases);
        row.setFailureCount(failures);
        row.setErrorCount(0);
        row.setSkippedCount(0);
        row.setPassRate(passRate);
        ingestRepository.save(row);
    }

    @Test
    void 成立报告成为门禁的真实读数() {
        Requirement r = requirement();
        report(r.getId(), TestReportIngest.Ownership.VERIFIED, 95.0, 100.0, 10, 0, 100.0);

        CoverageSummary cov = coverageAggregator.aggregate(r.getId());
        assertEquals(95.0, cov.line().percent(), 0.001);
        assertEquals(100.0, cov.branch().percent(), 0.001);
        assertEquals(10, cov.totalCases());

        GateResult gate = stageGate.judgeCoverage(MergedStageEnum.UNIT_TEST_VERIFY, r.getId());
        assertEquals(GateResult.Verdict.PASS, gate.verdict(), gate.detail());
    }

    /** 归属不符：数字在库里是真的，但门禁拿不到它——「报告对不上提交」不能被当作证据。 */
    @Test
    void 归属不符的报告不能用于放行() {
        Requirement r = requirement();
        report(r.getId(), TestReportIngest.Ownership.MISMATCH, 99.0, 100.0, 10, 0, 100.0);

        CoverageSummary cov = coverageAggregator.aggregate(r.getId());
        assertFalse(cov.line().collected(), "归属不符时不得把报告数字暴露给聚合");

        GateResult gate = stageGate.judgeCoverage(MergedStageEnum.UNIT_TEST_VERIFY, r.getId());
        assertEquals(GateResult.Verdict.NOT_VERIFIED, gate.verdict(), gate.detail());
    }

    /** 覆盖率满分但有用例失败 → FAIL（且原因必须是 TESTS_FAILED，不是覆盖率）。 */
    @Test
    void 用例失败在真库上也能阻断() {
        Requirement r = requirement();
        report(r.getId(), TestReportIngest.Ownership.VERIFIED, 100.0, 100.0, 10, 2, 80.0);

        GateResult gate = stageGate.judgeCoverage(MergedStageEnum.UNIT_TEST_VERIFY, r.getId());
        assertEquals(GateResult.Verdict.FAIL, gate.verdict());
        assertEquals(GateResult.Cause.TESTS_FAILED, gate.cause());
        assertTrue(gate.detail().contains("2 条用例失败"), gate.detail());
    }
}
