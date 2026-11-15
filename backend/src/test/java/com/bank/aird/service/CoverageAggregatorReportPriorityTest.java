package com.bank.aird.service;

import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.TestReportIngestRepository;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 聚合的取数优先级：<b>外部报告 > 阶段产物指标</b>，且「最新报告不成立」时<b>不回落到旧数</b>。
 *
 * <p>这条优先级是 v3.1 口径的核心：覆盖率与测试结论的唯一权威来源是外部报告。
 * 如果把「报告对不上提交」时的取值回落到 Mock/旧指标，就等于「这份证据不对，那我们还是用编的数吧」。</p>
 */
class CoverageAggregatorReportPriorityTest {

    private static final long REQ = 1L;

    private final ArtifactResultService artifactResultService = mock(ArtifactResultService.class);
    private final TestReportIngestRepository ingestRepository = mock(TestReportIngestRepository.class);
    private final CoverageAggregator aggregator = new CoverageAggregator(artifactResultService, ingestRepository);

    /** 阶段产物（Mock 或历史数据）：行 50 / 分支 60 / 接口 70、8 个用例。 */
    private void artifacts(MergedStageEnum stage, Map<String, Object> metrics) {
        Map<String, Object> file = new LinkedHashMap<>();
        file.put("fileName", "FooServiceTest.java");
        file.put("passed", true);
        file.put("metrics", metrics);

        Map<String, Object> group = new LinkedHashMap<>();
        group.put("userStoryId", 11L);
        group.put("files", List.of(file));
        when(artifactResultService.groupByStory(REQ, stage)).thenReturn(List.of(group));
    }

    private static Map<String, Object> unitMetrics() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("lineCoverage", 50.0);
        m.put("branchCoverage", 60.0);
        m.put("caseCount", 8);
        m.put("passRate", 100.0); // Mock 编出来的通过率，不应用于报告
        return m;
    }

    private static TestReportIngest report(TestReportIngest.Ownership ownership,
                                          Double line, Double branch, Integer cases,
                                          Integer failures, Double passRate) {
        TestReportIngest r = new TestReportIngest();
        r.setRequirementId(REQ);
        r.setStage(MergedStageEnum.UNIT_TEST_VERIFY);
        r.setOwnership(ownership);
        r.setReceiptState(ownership == TestReportIngest.Ownership.VERIFIED
                ? TestReportIngest.ReceiptState.PASS : TestReportIngest.ReceiptState.NOT_VERIFIED);
        r.setLineCoverage(line);
        r.setBranchCoverage(branch);
        r.setCaseCount(cases);
        r.setFailureCount(failures);
        r.setPassRate(passRate);
        return r;
    }

    private void ingest(TestReportIngest r) {
        // 只给 ⑥ 阶段挂这份报告：一行 test_report_ingest 属于某个阶段，
        // 若让两个阶段都取到同一行，用例数会被算两遍（真实库里不可能发生）。
        when(ingestRepository.findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(
                eq(REQ), eq(MergedStageEnum.UNIT_TEST_VERIFY)))
                .thenReturn(r == null ? Optional.empty() : Optional.of(r));
        when(ingestRepository.findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(
                eq(REQ), eq(MergedStageEnum.API_CASE_TEST)))
                .thenReturn(Optional.empty());
    }

    @Test
    void 有成立的外部报告时_以报告为准而不是产物指标() {
        artifacts(MergedStageEnum.UNIT_TEST_VERIFY, unitMetrics());
        ingest(report(TestReportIngest.Ownership.VERIFIED, 92.0, 100.0, 12, 0, 100.0));

        CoverageSummary cov = aggregator.aggregate(REQ);

        assertEquals(92.0, cov.line().percent(), 0.001, "报告的 92% 必须盖过 Mock 的 50%");
        assertEquals(100.0, cov.branch().percent(), 0.001);
        assertEquals(12, cov.totalCases());
        assertTrue(cov.passRate().collected());
        assertEquals(100.0, cov.passRate().percent(), 0.001);
    }

    /**
     * 最新报告归属不符 → 三项「未采集」，<b>不许</b>退回 Mock 的 50/60。
     *
     * <p>退回会让界面显示一个「看起来没问题」的数字，而真实情况是「最新的证据不可信」。</p>
     */
    @Test
    void 最新报告不成立时不回落到旧指标() {
        artifacts(MergedStageEnum.UNIT_TEST_VERIFY, unitMetrics());
        ingest(report(TestReportIngest.Ownership.MISMATCH, 92.0, 100.0, 12, 0, 100.0));

        CoverageSummary cov = aggregator.aggregate(REQ);

        assertFalse(cov.line().collected(), "归属不符时不得用报告的数");
        assertFalse(cov.branch().collected());
        assertFalse(cov.passRate().collected(), "也不得用 Mock 编的通过率");
    }

    @Test
    void 从未收到报告时沿用产物指标() {
        artifacts(MergedStageEnum.UNIT_TEST_VERIFY, unitMetrics());
        ingest(null);

        CoverageSummary cov = aggregator.aggregate(REQ);

        assertEquals(50.0, cov.line().percent(), 0.001);
        assertEquals(60.0, cov.branch().percent(), 0.001);
        assertFalse(cov.passRate().collected(), "Mock 的 passRate 是编的，不能当成实测通过率");
        assertEquals(8, cov.totalCases());
    }

    @Test
    void 用例失败数进入汇总并可用于门禁判断() {
        artifacts(MergedStageEnum.UNIT_TEST_VERIFY, unitMetrics());
        ingest(report(TestReportIngest.Ownership.VERIFIED, 95.0, 100.0, 10, 2, 80.0));

        CoverageSummary cov = aggregator.aggregate(REQ);

        assertEquals(2, cov.failedCases());
        assertTrue(cov.hasFailedCases());
        assertEquals(80.0, cov.passRate().percent(), 0.001);
    }

    /** 归属不符的报告不得把「失败用例」带进阻断理由——它的失败也不可信。 */
    @Test
    void 不成立报告里的失败数不参与判断() {
        artifacts(MergedStageEnum.UNIT_TEST_VERIFY, unitMetrics());
        ingest(report(TestReportIngest.Ownership.MISMATCH, 95.0, 100.0, 10, 3, 70.0));

        CoverageSummary cov = aggregator.aggregate(REQ);

        assertEquals(0, cov.failedCases());
        assertFalse(cov.hasFailedCases());
    }

    // ---------- 读数来源（ownership_basis → selfDeclared） ----------

    /**
     * 自证报告 → 汇总带 {@code selfDeclared=true}。
     *
     * <p>这是 R1 的核心：{@code ownership=VERIFIED} 有两种来路，可信度不同。
     * 不把这个来源传到汇总里，⑧ 报告的门禁表就只会显示「三项均达标」，
     * 看报告的人无法知道这些数字<b>没有外部锚点</b>。</p>
     */
    @Test
    void 自证报告在汇总里标记来源() {
        TestReportIngest r = report(TestReportIngest.Ownership.VERIFIED, 92.0, 100.0, 12, 0, 100.0);
        r.setOwnershipBasis(TestReportIngest.Basis.SELF_DECLARED);
        ingest(r);

        assertTrue(aggregator.aggregate(REQ).selfDeclared());
    }

    /** 与平台记录比对通过 → 不是自证，汇总里不得打这个标（否则来源标签会失去信息量）。 */
    @Test
    void 平台比对通过的报告不标自证() {
        TestReportIngest r = report(TestReportIngest.Ownership.VERIFIED, 92.0, 100.0, 12, 0, 100.0);
        r.setOwnershipBasis(TestReportIngest.Basis.PLATFORM);
        ingest(r);

        assertFalse(aggregator.aggregate(REQ).selfDeclared());
    }

    /** 存量行（V33 之前）basis 为空 = 来源未知：按非自证处理，不冒称。 */
    @Test
    void 存量行无来源时不冒称自证() {
        TestReportIngest r = report(TestReportIngest.Ownership.VERIFIED, 92.0, 100.0, 12, 0, 100.0);
        r.setOwnershipBasis(null);
        ingest(r);

        assertFalse(aggregator.aggregate(REQ).selfDeclared());
    }

    /** ⑥⑦ 任一阶段用了自证报告，整批数字就没有外部锚点——汇总只能整体标一次。 */
    @Test
    void 只有七阶段是自证时也算自证() {
        artifacts(MergedStageEnum.API_CASE_TEST, unitMetrics());
        TestReportIngest apiRow = report(TestReportIngest.Ownership.VERIFIED, null, null, 5, 0, 100.0);
        apiRow.setStage(MergedStageEnum.API_CASE_TEST);
        apiRow.setOwnershipBasis(TestReportIngest.Basis.SELF_DECLARED);
        when(ingestRepository.findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(
                eq(REQ), eq(MergedStageEnum.UNIT_TEST_VERIFY)))
                .thenReturn(Optional.empty());
        when(ingestRepository.findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(
                eq(REQ), eq(MergedStageEnum.API_CASE_TEST)))
                .thenReturn(Optional.of(apiRow));

        assertTrue(aggregator.aggregate(REQ).selfDeclared());
    }
}
