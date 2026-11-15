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

    // ---------- ⑦ 是否有可判定的证据（apiEvidenceUsable） ----------

    /** ⑦ 收到成立报告 → apiReportVerified=true（⑦ 降级后唯一还能判的东西）。 */
    @Test
    void 七阶段有可判定报告时标记证据可用() {
        artifacts(MergedStageEnum.UNIT_TEST_VERIFY, unitMetrics());
        artifacts(MergedStageEnum.API_CASE_TEST, unitMetrics());
        when(ingestRepository.findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(
                eq(REQ), eq(MergedStageEnum.UNIT_TEST_VERIFY))).thenReturn(Optional.empty());
        TestReportIngest apiRow = report(TestReportIngest.Ownership.VERIFIED, null, null, 8, 0, 100.0);
        apiRow.setStage(MergedStageEnum.API_CASE_TEST);
        when(ingestRepository.findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(
                eq(REQ), eq(MergedStageEnum.API_CASE_TEST))).thenReturn(Optional.of(apiRow));

        assertTrue(aggregator.aggregate(REQ).apiEvidenceUsable());
    }

    /**
     * ⑦ 最新报告<b>对不上提交</b> → 仍算「没有可判定报告」。
     *
     * <p>「有一份对不上的报告」不等于「有报告」。若这里判成有，⑦ 就会因为「文件级 passed」被放行，
     * 而实际上没有任何一份证据是成立的——这正是 {@code StageNumbers.fromReport} 不能兼作
     * 「有没有报告」的原因（{@code none()} 的 fromReport 也是 true）。</p>
     */
    @Test
    void 七阶段最新报告不成立时证据不可用() {
        artifacts(MergedStageEnum.UNIT_TEST_VERIFY, unitMetrics());
        artifacts(MergedStageEnum.API_CASE_TEST, unitMetrics());
        when(ingestRepository.findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(
                eq(REQ), eq(MergedStageEnum.UNIT_TEST_VERIFY))).thenReturn(Optional.empty());
        TestReportIngest apiRow = report(TestReportIngest.Ownership.MISMATCH, null, null, 8, 0, 100.0);
        apiRow.setStage(MergedStageEnum.API_CASE_TEST);
        when(ingestRepository.findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(
                eq(REQ), eq(MergedStageEnum.API_CASE_TEST))).thenReturn(Optional.of(apiRow));

        assertFalse(aggregator.aggregate(REQ).apiEvidenceUsable(),
                "对不上提交的报告不能算「有可判定报告」");
    }

    /**
     * 解析失败的行：{@code ownership} 仍是 VERIFIED，但 {@code receiptState=NOT_VERIFIED}、
     * {@code caseCount=null} → <b>证据不可用</b>。
     *
     * <p>这条钉的正是「不能用 ownership 判有没有证据」：按 ownership 判的话，开发传一份截断的
     * {@code TEST-*.xml} 会得到「⑥ 阻断、⑦ 通过」，而面板那一行写着「未验证」。</p>
     */
    @Test
    void 七阶段报告解析失败时证据不可用() {
        artifacts(MergedStageEnum.UNIT_TEST_VERIFY, unitMetrics());
        artifacts(MergedStageEnum.API_CASE_TEST, unitMetrics());
        when(ingestRepository.findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(
                eq(REQ), eq(MergedStageEnum.UNIT_TEST_VERIFY))).thenReturn(Optional.empty());
        TestReportIngest broken = new TestReportIngest();
        broken.setRequirementId(REQ);
        broken.setStage(MergedStageEnum.API_CASE_TEST);
        // 归属对上了（build-info 是对的），但报告本身解析不了
        broken.setOwnership(TestReportIngest.Ownership.VERIFIED);
        broken.setReceiptState(TestReportIngest.ReceiptState.NOT_VERIFIED);
        broken.setCaseCount(null);
        when(ingestRepository.findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(
                eq(REQ), eq(MergedStageEnum.API_CASE_TEST))).thenReturn(Optional.of(broken));

        assertFalse(aggregator.aggregate(REQ).apiEvidenceUsable(),
                "ownership=VERIFIED 不等于有可判定的用例结果：解析失败没有 caseCount");
    }

    /**
     * 全 skipped（cases=10 / skipped=10）→ 证据不可用。
     *
     * <p>与「0 个用例」是同一件事的两种写法：没有任何断言被执行过。只看 {@code caseCount}
     * 会放过它——因为 {@code executed = cases - skipped = 0} 时通过率不采集，
     * {@code hasFailedCases()} 也为假，⑦ 就放行了。</p>
     */
    @Test
    void 七阶段全跳过时证据不可用() {
        artifacts(MergedStageEnum.UNIT_TEST_VERIFY, unitMetrics());
        artifacts(MergedStageEnum.API_CASE_TEST, unitMetrics());
        when(ingestRepository.findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(
                eq(REQ), eq(MergedStageEnum.UNIT_TEST_VERIFY))).thenReturn(Optional.empty());
        TestReportIngest allSkipped = report(TestReportIngest.Ownership.VERIFIED, null, null, 10, 0, null);
        allSkipped.setStage(MergedStageEnum.API_CASE_TEST);
        allSkipped.setSkippedCount(10);
        allSkipped.setReceiptState(TestReportIngest.ReceiptState.PASS);
        when(ingestRepository.findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(
                eq(REQ), eq(MergedStageEnum.API_CASE_TEST))).thenReturn(Optional.of(allSkipped));

        assertFalse(aggregator.aggregate(REQ).apiEvidenceUsable(),
                "全跳过等同于没跑：executed = cases - skipped = 0");
    }

    /** 有用例结果但跑的是空集（caseCount=0）→ 仍算没有证据：0 个用例证明不了「没有失败」。 */
    @Test
    void 七阶段零用例时证据不可用() {
        artifacts(MergedStageEnum.UNIT_TEST_VERIFY, unitMetrics());
        artifacts(MergedStageEnum.API_CASE_TEST, unitMetrics());
        when(ingestRepository.findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(
                eq(REQ), eq(MergedStageEnum.UNIT_TEST_VERIFY))).thenReturn(Optional.empty());
        TestReportIngest empty = report(TestReportIngest.Ownership.VERIFIED, null, null, 0, 0, null);
        empty.setStage(MergedStageEnum.API_CASE_TEST);
        when(ingestRepository.findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(
                eq(REQ), eq(MergedStageEnum.API_CASE_TEST))).thenReturn(Optional.of(empty));

        assertFalse(aggregator.aggregate(REQ).apiEvidenceUsable(),
                "跑了 0 个用例不能当「没有失败」的证据");
    }

    /** ⑥ 有成立报告不能顺带让 ⑦ 也「有证据」——两个阶段各论各的证据。 */
    @Test
    void 六阶段有报告不代表七阶段证据可用() {
        artifacts(MergedStageEnum.UNIT_TEST_VERIFY, unitMetrics());
        artifacts(MergedStageEnum.API_CASE_TEST, unitMetrics());
        ingest(report(TestReportIngest.Ownership.VERIFIED, 92.0, 100.0, 12, 0, 100.0));

        assertFalse(aggregator.aggregate(REQ).apiEvidenceUsable(),
                "⑥ 的 surefire 不能当 ⑦ 的证据");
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
