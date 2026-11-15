package com.bank.aird.service;

import com.bank.aird.enums.MergedStageEnum;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * ⑥⑦ 阶段门禁的<b>唯一判定处</b>：文件级结果 + 覆盖率，合成一个 {@link GateResult}。
 *
 * <h3>它修的是哪一种谎（AC-37）</h3>
 * <p>改之前，阶段放行只看文件级 {@code passed} 布尔；而报告里的三态覆盖率由
 * {@code PipelineService} 另算一份，两者零连接。于是「报告写未采集、阶段照样通过」是可能的——
 * 用户看到「未采集」会以为系统已经判过「这份报告没采到」，实际上判定与报告无关。</p>
 *
 * <p>现在两处读<b>同一次</b> {@link CoverageAggregator#aggregate} 的结果、用<b>同一个</b>
 * {@link CoverageGate#judge} 判：报告显示「未采集」时，门禁必然是
 * {@link GateResult.Verdict#NOT_VERIFIED}，阶段过不去。</p>
 *
 * <h3>判定顺序：FAIL 优先于 NOT_VERIFIED，两者都优先于 PASS</h3>
 * <ol>
 *   <li>有文件 {@code passed != true} → {@code FAIL / FILES_NOT_PASSED}；</li>
 *   <li>覆盖率采到了但未达阈值 → {@code FAIL / COVERAGE_FAILED}；</li>
 *   <li>覆盖率没采到 → {@code NOT_VERIFIED / COVERAGE_NOT_COLLECTED}（<b>不判通过</b>）；</li>
 *   <li>以上都没有 → {@code PASS}。</li>
 * </ol>
 * <p>FAIL 排在最前，是因为它信息量最强（已经知道不合格）；不该被「还有项没采到」盖住。</p>
 *
 * <h3>哪些阶段看覆盖率</h3>
 * <p>只有 ⑥ 单元测试（行/分支）与 ⑦ 接口测试（接口覆盖率）有覆盖率语义。⑤ 代码生成没有——
 * 给它加覆盖率要求是凭空造门禁。</p>
 */
@Component
public class StageGate {

    private final CoverageAggregator coverageAggregator;

    public StageGate(CoverageAggregator coverageAggregator) {
        this.coverageAggregator = coverageAggregator;
    }

    /** 该阶段是否受覆盖率门禁约束。 */
    public boolean requiresCoverage(MergedStageEnum stage) {
        return stage == MergedStageEnum.UNIT_TEST_VERIFY || stage == MergedStageEnum.API_CASE_TEST;
    }

    /**
     * 文件级判定：任一文件 {@code passed != true} 即不通过。
     *
     * @param fileResults AI 返回并已解析的文件级结果
     */
    public GateResult judgeFiles(List<Map<String, Object>> fileResults) {
        if (fileResults == null) {
            // 没有结果不等于通过：null 进到这里说明调用方漏了数据，按未采集处理更安全
            return GateResult.notVerified(GateResult.Cause.NO_FILE_RESULTS, "无文件级执行结果");
        }
        StringBuilder bad = new StringBuilder();
        for (Map<String, Object> fr : fileResults) {
            if (!Boolean.TRUE.equals(fr.get("passed"))) {
                if (bad.length() > 0) {
                    bad.append("、");
                }
                bad.append(fr.get("fileName"));
            }
        }
        if (bad.length() > 0) {
            return GateResult.fail(GateResult.Cause.FILES_NOT_PASSED, "文件未达标：" + bad);
        }
        return GateResult.pass();
    }

    /**
     * 覆盖率判定：与报告「实测/结论」两列<b>同源</b>。
     *
     * <p>本方法内部就是报告渲染时走的那条路（{@link CoverageAggregator} →
     * {@link CoverageGate#judge}），所以「报告说未采集」与「门禁说通过」不可能同时成立。</p>
     *
     * @param stage         阶段
     * @param requirementId 需求 id
     */
    public GateResult judgeCoverage(MergedStageEnum stage, Long requirementId) {
        if (!requiresCoverage(stage)) {
            return GateResult.pass();
        }
        CoverageSummary summary = coverageAggregator.aggregate(requirementId);
        // 用例失败优先于覆盖率：覆盖率再高，有失败用例也不能放行。
        // 这条来自外部报告（surefire/junit），是平台在报告接收链路落地之前根本看不到的事实。
        if (summary.hasFailedCases()) {
            return GateResult.fail(GateResult.Cause.TESTS_FAILED,
                    "外部报告显示 " + summary.failedCases() + " 条用例失败（通过率 "
                            + CoverageGate.measuredText(summary.passRate()) + "），需先修复失败用例");
        }
        if (stage == MergedStageEnum.UNIT_TEST_VERIFY) {
            return judgeSamples("单元测试行覆盖率", summary.line(), CoverageGate.LINE_THRESHOLD,
                    "单元测试分支覆盖率", summary.branch(), CoverageGate.BRANCH_THRESHOLD);
        }
        return judgeSamples("接口测试覆盖率", summary.api(), CoverageGate.API_THRESHOLD, null, null, 0);
    }

    /** 一个或两个采样：先看有没有 FAIL，再看有没有 NOT_VERIFIED。 */
    private GateResult judgeSamples(String name1, CoverageSample s1, double t1,
                                    String name2, CoverageSample s2, double t2) {
        CoverageGate.Verdict v1 = CoverageGate.judge(s1, t1);
        CoverageGate.Verdict v2 = name2 == null ? CoverageGate.Verdict.PASS : CoverageGate.judge(s2, t2);

        if (v1 == CoverageGate.Verdict.FAIL || v2 == CoverageGate.Verdict.FAIL) {
            StringBuilder sb = new StringBuilder("覆盖率未达标：");
            if (v1 == CoverageGate.Verdict.FAIL) {
                sb.append(name1).append(" ").append(CoverageGate.measuredText(s1)).append("；");
            }
            if (v2 == CoverageGate.Verdict.FAIL) {
                sb.append(name2).append(" ").append(CoverageGate.measuredText(s2)).append("；");
            }
            return GateResult.fail(GateResult.Cause.COVERAGE_FAILED, sb.toString());
        }
        if (v1 == CoverageGate.Verdict.NOT_VERIFIED || v2 == CoverageGate.Verdict.NOT_VERIFIED) {
            StringBuilder sb = new StringBuilder("覆盖率未采集，无法判定是否通过：");
            if (v1 == CoverageGate.Verdict.NOT_VERIFIED) {
                sb.append(name1).append("；");
            }
            if (v2 == CoverageGate.Verdict.NOT_VERIFIED) {
                sb.append(name2).append("；");
            }
            sb.append("请先接入执行结果回填（平台不自行跑测试）");
            return GateResult.notVerified(GateResult.Cause.COVERAGE_NOT_COLLECTED, sb.toString());
        }
        return GateResult.pass();
    }

    /**
     * 合成一个阶段的判定（文件级 + 覆盖率）。
     *
     * <p>顺序与 {@link #judgeFiles}、{@link #judgeCoverage} 一致：文件不过先报文件；
     * 文件过了再看覆盖率。</p>
     */
    public GateResult judge(MergedStageEnum stage, Long requirementId, List<Map<String, Object>> fileResults) {
        GateResult files = judgeFiles(fileResults);
        if (!files.passed()) {
            return files;
        }
        return judgeCoverage(stage, requirementId);
    }
}
