package com.bank.aird.service;

/**
 * 一次覆盖率聚合的结果：三个采样 + 用例总数。
 *
 * <p><b>为什么要有这个类型</b>：聚合逻辑原先只活在 {@code PipelineService.generateTestReport} 里，
 * 于是「报告显示什么」由它算，「阶段放行判什么」完全不算——两套读数互不知道对方存在（AC-37）。
 * 把聚合结果变成一个可传递的值，报告与门禁就能读<b>同一次</b>聚合。</p>
 *
 * <p>未采集用 {@link CoverageSample#notCollected()} 表达，不用 0：0 在下游只能被读成
 * 「测了，结果 0%」。</p>
 */
public record CoverageSummary(CoverageSample line, CoverageSample branch, CoverageSample api, int totalCases) {

    /** 一条数据都没有时的形态：三项皆未采集、用例数 0。 */
    public static CoverageSummary empty() {
        return new CoverageSummary(CoverageSample.notCollected(), CoverageSample.notCollected(),
                CoverageSample.notCollected(), 0);
    }

    /** 三项中是否有任何一项没采到。 */
    public boolean anyNotCollected() {
        return CoverageGate.anyNotCollected(line, branch, api);
    }
}
