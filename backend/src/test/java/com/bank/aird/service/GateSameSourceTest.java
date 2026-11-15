package com.bank.aird.service;

import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.service.codegen.TestReportComposer;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * AC-37 的核心判据：<b>报告「实测」列与门禁放行读数必须同源</b>。
 *
 * <p>这条不能靠「两处都写着 CoverageGate」来证明——改之前两处代码也都调着同一个类，
 * 只是<b>各算各的聚合</b>（报告自己算均值，门禁压根不算）。所以本类用<b>同一份
 * artifact 数据</b>同时驱动两条路，看它们说的是不是同一件事：</p>
 *
 * <ol>
 *   <li>metrics 缺失 → 报告表格写「未采集（未验证）」，<b>且</b>门禁不是 PASS；</li>
 *   <li>metrics 齐全 → 报告写真实数值，<b>且</b>门禁 PASS；</li>
 *   <li>数值未达阈值 → 报告写「未达标」，<b>且</b>门禁 FAIL。</li>
 * </ol>
 *
 * <p>三条都成立，才谈得上「同源」。只要有一条两边不一致，用户就会看到
 * 「界面说没数据、系统却放行了」——那正是 AC-37 定义的那种谎。</p>
 */
class GateSameSourceTest {

    private static final long REQ = 1L;

    private final ArtifactResultService artifactResultService = mock(ArtifactResultService.class);
    private final com.bank.aird.repository.TestReportIngestRepository ingestRepository =
            mock(com.bank.aird.repository.TestReportIngestRepository.class);
    private final CoverageAggregator aggregator =
            new CoverageAggregator(artifactResultService, ingestRepository);
    private final StageGate gate = new StageGate(aggregator);
    private final TestReportComposer composer = new TestReportComposer();

    /** 造一份「某阶段有执行结果」的 groupByStory 返回结构。 */
    private void artifactsOf(MergedStageEnum stage, Map<String, Object> metrics) {
        Map<String, Object> file = new LinkedHashMap<>();
        file.put("fileName", "TransferService.java");
        file.put("passed", true);
        file.put("metrics", metrics);

        Map<String, Object> group = new LinkedHashMap<>();
        group.put("userStoryId", 11L);
        group.put("storyCode", "STORY-1");
        group.put("files", List.of(file));

        when(artifactResultService.groupByStory(REQ, stage)).thenReturn(List.of(group));
    }

    private String reportOf(CoverageSummary cov) {
        return composer.render("转账限额", "REQ-T1", 1, cov);
    }

    // ---------- 1. 没有 metrics：报告说未采集，门禁也不许通过 ----------

    @Test
    void 覆盖率未采集时_报告与门禁说同一件事() {
        // 该阶段有文件级结果（passed=true），但执行器没回填任何覆盖率指标
        artifactsOf(MergedStageEnum.UNIT_TEST_VERIFY, Map.of("caseCount", 8));

        CoverageSummary cov = aggregator.aggregate(REQ);
        String report = reportOf(cov);
        GateResult verdict = gate.judgeCoverage(MergedStageEnum.UNIT_TEST_VERIFY, REQ);

        assertTrue(report.contains("未采集（未验证）"),
                "报告必须如实写未采集。实际：\n" + report);
        assertNotEquals(GateResult.Verdict.PASS, verdict.verdict(),
                "报告写「未采集」而门禁放行，就是 AC-37 那条「界面替后端撒谎」。实际：" + verdict);
        assertEquals(GateResult.Cause.COVERAGE_NOT_COLLECTED, verdict.cause());
    }

    // ---------- 2. metrics 齐全：两边都说达标 ----------

    @Test
    void 覆盖率齐全时_报告与门禁都说达标() {
        artifactsOf(MergedStageEnum.UNIT_TEST_VERIFY,
                Map.of("caseCount", 8, "lineCoverage", 95.0, "branchCoverage", 100.0));
        artifactsOf(MergedStageEnum.API_CASE_TEST, Map.of("caseCount", 6, "apiCoverage", 100.0));

        CoverageSummary cov = aggregator.aggregate(REQ);
        String report = reportOf(cov);
        GateResult verdict = gate.judgeCoverage(MergedStageEnum.UNIT_TEST_VERIFY, REQ);

        assertTrue(report.contains("| 单元测试行覆盖率 | ≥ 90% | 95.0% | 达标 |"), report);
        assertTrue(report.contains("| 单元测试分支覆盖率 | = 100% | 100.0% | 达标 |"), report);
        assertEquals(GateResult.Verdict.PASS, verdict.verdict(),
                "报告写达标，门禁也必须放行：" + verdict);
        assertEquals(14, cov.totalCases(), "用例数同一次聚合给出（8 + 6）");
    }

    // ---------- 3. 未达阈值：两边都说未达标 ----------

    @Test
    void 覆盖率未达阈值时_报告与门禁都说未达标() {
        artifactsOf(MergedStageEnum.UNIT_TEST_VERIFY,
                Map.of("caseCount", 8, "lineCoverage", 60.0, "branchCoverage", 100.0));

        CoverageSummary cov = aggregator.aggregate(REQ);
        String report = reportOf(cov);
        GateResult verdict = gate.judgeCoverage(MergedStageEnum.UNIT_TEST_VERIFY, REQ);

        assertTrue(report.contains("| 单元测试行覆盖率 | ≥ 90% | 60.0% | 未达标 |"), report);
        assertEquals(GateResult.Verdict.FAIL, verdict.verdict(), verdict.toString());
        assertEquals(GateResult.Cause.COVERAGE_FAILED, verdict.cause());
    }

    // ---------- 4. 一项采到、一项没采到：不许因为「有一项达标」就整体放行 ----------

    @Test
    void 部分采集时门禁仍不通过() {
        artifactsOf(MergedStageEnum.UNIT_TEST_VERIFY, Map.of("caseCount", 8, "lineCoverage", 95.0));

        CoverageSummary cov = aggregator.aggregate(REQ);
        String report = reportOf(cov);
        GateResult verdict = gate.judgeCoverage(MergedStageEnum.UNIT_TEST_VERIFY, REQ);

        assertTrue(report.contains("| 单元测试分支覆盖率 | = 100% | 未采集 | 未采集（未验证） |"), report);
        assertFalse(verdict.passed(),
                "行覆盖率达标、分支覆盖率没采到 —— 仍不能判通过：" + verdict);
    }
}
