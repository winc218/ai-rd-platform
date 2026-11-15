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
 * <h3>各阶段门禁项（v3.2：⑦ 已降级）</h3>
 * <p>⑥ 单元测试：<b>覆盖率（行 ≥90%、分支 100%）+ 用例无失败</b>——两种数据都有外部来源
 * （jacoco 给行/分支，surefire 给用例结果）。</p>
 * <p>⑦ 接口测试：<b>只判「接口用例无阻断失败」</b>。接口覆盖率<b>本期未接入</b>——它需要
 * 「用例 ↔ 接口清单」映射，而 jacoco/surefire 都不含这个信息，平台没有任何通道能产出它。
 * 继续按覆盖率判 ⑦ 的后果不是「误放行」，而是<b>永远判不了</b>（读数恒为未采集 → 恒
 * {@code NOT_VERIFIED}），同样使 ⑦ 不可用。客户 2026-11-15 拍板「本期不做，⑦ 门禁降级」。</p>
 * <p>⑤ 代码生成：没有覆盖率语义，也就没有门禁——给它加要求是凭空造规则。</p>
 */
@Component
public class StageGate {

    private final CoverageAggregator coverageAggregator;

    public StageGate(CoverageAggregator coverageAggregator) {
        this.coverageAggregator = coverageAggregator;
    }

    /**
     * 该阶段是否受门禁约束（需要读聚合结果）。
     *
     * <p>⑦ 仍返回 {@code true}：它虽然不看覆盖率，但要看<b>用例失败</b>——那也是从外部报告聚合来的，
     * 同样要走 {@link CoverageAggregator}。真正区分「判什么」的是 {@link #judgeCoverage}。</p>
     */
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
     * 阶段门禁判定：与报告「实测/结论」两列<b>同源</b>。
     *
     * <p>本方法内部就是报告渲染时走的那条路（{@link CoverageAggregator} →
     * {@link CoverageGate#judge}），所以「报告说未采集」与「门禁说通过」不可能同时成立。</p>
     *
     * <p><b>⑦ 不再判接口覆盖率</b>（v3.2）：平台没有「用例 ↔ 接口清单」映射，接口覆盖率恒为
     * 未采集，按它判就是让 ⑦ 永远停在 {@code NOT_VERIFIED}——那不是保守，是坏。⑧ 报告表里
     * 这一项也已改成「未接入（平台无采集通道）」，两处口径一致。</p>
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
        // ⑥⑦ 都看这一条——它是 ⑦ 降级后仅存的门禁项。
        if (summary.hasFailedCases()) {
            return GateResult.fail(GateResult.Cause.TESTS_FAILED,
                    "外部报告显示 " + summary.failedCases() + " 条用例失败（通过率 "
                            + CoverageGate.measuredText(summary.passRate()) + "），需先修复失败用例");
        }
        if (stage == MergedStageEnum.API_CASE_TEST) {
            // 接口覆盖率本期未接入：不判它，也不把它算成「缺数据」。没有通道 ≠ 这次没拿到，
            // 拿「等一份报告」去描述一个不存在的通道，会让人一直等一个不会发生的事。
            return GateResult.pass();
        }
        return judgeSamples("单元测试行覆盖率", summary.line(), CoverageGate.LINE_THRESHOLD,
                "单元测试分支覆盖率", summary.branch(), CoverageGate.BRANCH_THRESHOLD);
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
