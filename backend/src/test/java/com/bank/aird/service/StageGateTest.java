package com.bank.aird.service;

import com.bank.aird.enums.MergedStageEnum;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ⑥⑦ 门禁判定（AC-37）：三种结论必须分得开，且「没采到」不构成通过。
 *
 * <p>改之前，阶段放行只读文件级 {@code passed} 布尔——覆盖率采没采到都不影响判定。
 * 于是报告可以写「未采集」而阶段照过。本类钉的是反过来：</p>
 * <ul>
 *   <li>覆盖率未采集 → {@code NOT_VERIFIED}，<b>不是 PASS</b>；</li>
 *   <li>覆盖率采到但未达阈值 → {@code FAIL}；</li>
 *   <li>FAIL 优先于 NOT_VERIFIED（已知不合格的信息量更大，不该被「还有项没采到」盖住）；</li>
 *   <li>⑤ 代码生成没有覆盖率语义，不许凭空加门禁。</li>
 * </ul>
 */
class StageGateTest {

    private static final long REQ = 1L;

    private final CoverageAggregator aggregator = mock(CoverageAggregator.class);
    private final StageGate gate = new StageGate(aggregator);

    private void coverageOf(CoverageSample line, CoverageSample branch, CoverageSample api) {
        when(aggregator.aggregate(REQ)).thenReturn(new CoverageSummary(line, branch, api, 0));
    }

    /** 外部报告里有失败用例：覆盖率再高也不能放行（v3.1 起平台才看得到这个事实）。 */
    @Test
    void 有用例失败时覆盖率达标也不放行() {
        when(aggregator.aggregate(REQ)).thenReturn(new CoverageSummary(
                CoverageSample.of(95.0), CoverageSample.of(100.0), CoverageSample.of(100.0),
                10, CoverageSample.of(80.0), 2));

        GateResult result = gate.judgeCoverage(MergedStageEnum.UNIT_TEST_VERIFY, REQ);

        assertEquals(GateResult.Verdict.FAIL, result.verdict());
        assertEquals(GateResult.Cause.TESTS_FAILED, result.cause(),
                "用例失败与覆盖率不达标必须分开：前者改代码，后者补用例");
        assertTrue(result.detail().contains("2 条用例失败"), result.detail());
    }

    /** 用例全过（通过率 100%、失败 0）时，不应被失败判定误伤。 */
    @Test
    void 用例全过不影响达标判定() {
        when(aggregator.aggregate(REQ)).thenReturn(new CoverageSummary(
                CoverageSample.of(95.0), CoverageSample.of(100.0), CoverageSample.of(100.0),
                10, CoverageSample.of(100.0), 0));

        GateResult result = gate.judgeCoverage(MergedStageEnum.UNIT_TEST_VERIFY, REQ);

        assertEquals(GateResult.Verdict.PASS, result.verdict());
    }

    private static List<Map<String, Object>> files(boolean passed) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("fileName", "TransferService.java");
        f.put("passed", passed);
        return List.of(f);
    }

    @Test
    void 覆盖率达标且文件全过时放行() {
        coverageOf(CoverageSample.of(95.0), CoverageSample.of(100.0), CoverageSample.of(100.0));

        GateResult r = gate.judge(MergedStageEnum.UNIT_TEST_VERIFY, REQ, files(true));

        assertEquals(GateResult.Verdict.PASS, r.verdict(), "达标就该放行：" + r);
        assertTrue(r.passed());
    }

    @Test
    void 覆盖率未采集时不得放行() {
        coverageOf(CoverageSample.notCollected(), CoverageSample.notCollected(), CoverageSample.notCollected());

        GateResult r = gate.judge(MergedStageEnum.UNIT_TEST_VERIFY, REQ, files(true));

        assertEquals(GateResult.Verdict.NOT_VERIFIED, r.verdict(),
                "文件都过了，但覆盖率没采到——不能判通过：" + r);
        assertEquals(GateResult.Cause.COVERAGE_NOT_COLLECTED, r.cause(),
                "原因必须可被机器读：下一步是「接执行器」，不是「改代码」");
        assertFalse(r.passed(), "NOT_VERIFIED 不构成通过");
    }

    @Test
    void 采到但未达阈值判未达标() {
        coverageOf(CoverageSample.of(95.0), CoverageSample.of(50.0), CoverageSample.of(100.0));

        GateResult r = gate.judge(MergedStageEnum.UNIT_TEST_VERIFY, REQ, files(true));

        assertEquals(GateResult.Verdict.FAIL, r.verdict(), "分支覆盖率 50% < 100%：" + r);
        assertEquals(GateResult.Cause.COVERAGE_FAILED, r.cause());
        assertTrue(String.valueOf(r.detail()).contains("分支覆盖率"),
                "说明要点出是哪一项没过：" + r.detail());
    }

    @Test
    void 文件未达标优先于覆盖率未采集() {
        coverageOf(CoverageSample.notCollected(), CoverageSample.notCollected(), CoverageSample.notCollected());

        GateResult r = gate.judge(MergedStageEnum.UNIT_TEST_VERIFY, REQ, files(false));

        assertEquals(GateResult.Verdict.FAIL, r.verdict(),
                "已经知道文件不合格，这个信息比「还有项没采到」更强，不该被盖住：" + r);
        assertEquals(GateResult.Cause.FILES_NOT_PASSED, r.cause());
    }

    @Test
    void 代码生成阶段不看覆盖率() {
        coverageOf(CoverageSample.notCollected(), CoverageSample.notCollected(), CoverageSample.notCollected());

        GateResult r = gate.judge(MergedStageEnum.CODE_GEN_REVIEW, REQ, files(true));

        assertEquals(GateResult.Verdict.PASS, r.verdict(),
                "⑤ 没有覆盖率语义，给它加门禁是凭空造规则：" + r);
        assertFalse(gate.requiresCoverage(MergedStageEnum.CODE_GEN_REVIEW));
        assertTrue(gate.requiresCoverage(MergedStageEnum.UNIT_TEST_VERIFY));
        assertTrue(gate.requiresCoverage(MergedStageEnum.API_CASE_TEST));
    }

    /**
     * ⑦ 接口测试：<b>不再判接口覆盖率</b>（v3.2 降级）。
     *
     * <p>原用例是「接口测试阶段看接口覆盖率」（api=80% → FAIL）。改的原因是平台没有
     * 「用例 ↔ 接口清单」映射，接口覆盖率恒为未采集，按它判等于让 ⑦ 永远 {@code NOT_VERIFIED}
     * ——那不是保守，是把 ⑦ 判死。客户 2026-11-15 拍板「本期不做，⑦ 门禁降级」。</p>
     *
     * <p>现在 ⑦ 唯一看的门禁项是「接口用例无阻断失败」，由下面这条和失败用例那条共同钉住。</p>
     */
    @Test
    void 接口测试阶段不再按接口覆盖率判定() {
        // api 采样哪怕写着 80%（模拟演示数据里的产物指标），也不得影响 ⑦ 的判定
        coverageOf(CoverageSample.of(95.0), CoverageSample.of(100.0), CoverageSample.of(80.0));

        GateResult r = gate.judge(MergedStageEnum.API_CASE_TEST, REQ, files(true));

        assertEquals(GateResult.Verdict.PASS, r.verdict(),
                "接口覆盖率本期未接入，不该再拿它挡 ⑦：" + r);
        assertFalse(String.valueOf(r.detail()).contains("接口测试覆盖率"),
                "⑦ 的判定说明里不该再出现接口覆盖率：" + r.detail());
    }

    /** ⑦ 降级后仅存的门禁项：接口用例有阻断失败就不放行（与覆盖率无关）。 */
    @Test
    void 接口测试阶段有用例失败即不放行() {
        when(aggregator.aggregate(REQ)).thenReturn(new CoverageSummary(
                CoverageSample.of(95.0), CoverageSample.of(100.0), CoverageSample.notCollected(),
                12, CoverageSample.of(83.33), 2));

        GateResult r = gate.judge(MergedStageEnum.API_CASE_TEST, REQ, files(true));

        assertEquals(GateResult.Verdict.FAIL, r.verdict(), "有用例失败必须挡住 ⑦：" + r);
        assertEquals(GateResult.Cause.TESTS_FAILED, r.cause(), "原因必须是「用例失败」而不是「覆盖率未达标」");
    }

    @Test
    void 没有文件级结果也不得放行() {
        GateResult r = gate.judgeFiles(null);

        assertEquals(GateResult.Verdict.NOT_VERIFIED, r.verdict(), "缺数据不能当通过");
        assertEquals(GateResult.Cause.NO_FILE_RESULTS, r.cause());
    }
}
