package com.bank.aird.service;

/**
 * 覆盖率门禁的<b>唯一一份真值来源</b>：阈值、三态判定、渲染文字，全在这里。
 *
 * <p><b>为什么必须抽出来</b>：原来这套判定只活在 {@code MockAiService} 的
 * {@code private enum CoverageVerdict} + {@code judge()} + {@code gateRow()} 里。⑧ 要变成
 * 「表格由平台渲染、模型只写叙述」时，最省事的做法是在 {@code TestReportComposer} 里抄一份
 * 同样逻辑——那就等于把「两份真值来源」这个病从 ⑦ 搬到 ⑧：Mock 链路判「未采集」、
 * 真实链路判「未达标」，用户看同一个需求的两份报告会得到两个结论。</p>
 *
 * <p>所以这里把三态<b>提到公共类型</b>，Mock 与真实两条路都调它。想再写出分叉，
 * 得先绕开这个类显式另写一份——那是看得见的。</p>
 *
 * <h3>三态为什么是三态而不是两态</h3>
 * <p>「没采集到」既不是达标也不是未达标。折成 {@code 0} 去比阈值，会把「没测」判成
 * 「测了没过」——这是把「不知道」伪装成一个业务结论。反过来把「未采集」算成通过，
 * 就是拿缺数据当验收。本类的工作就是让第三种情况有名字。</p>
 */
public final class CoverageGate {

    /** 单元测试行覆盖率下限。 */
    public static final double LINE_THRESHOLD = 90.0;

    /** 单元测试分支覆盖率下限。 */
    public static final double BRANCH_THRESHOLD = 100.0;

    /** 接口测试覆盖率下限。 */
    public static final double API_THRESHOLD = 100.0;

    /** 门禁三态：达标 / 未达标 / 未采集（没测既不是达标也不是未达标）。 */
    public enum Verdict { PASS, FAIL, NOT_VERIFIED }

    private CoverageGate() {
    }

    /**
     * 按阈值判定，但<b>没采集到就不判</b>。
     *
     * <p>刻意不把「未采集」当 0 去比较：那会把「没测」判成「未达标」。</p>
     */
    public static Verdict judge(CoverageSample sample, double threshold) {
        if (sample == null || !sample.collected()) {
            return Verdict.NOT_VERIFIED;
        }
        return sample.percent() >= threshold ? Verdict.PASS : Verdict.FAIL;
    }

    /**
     * 实测列的渲染文字。
     *
     * <p>未采集时写「未采集」而不是 {@code 0.0%}：表格里的数字会被读者当作实测结果，
     * 写 0 等于替执行结果编了一个数。</p>
     */
    public static String measuredText(CoverageSample sample) {
        return sample == null || !sample.collected() ? "未采集" : round1(sample.percent()) + "%";
    }

    /** 结论列的渲染文字。 */
    public static String verdictText(Verdict verdict) {
        return switch (verdict) {
            case PASS -> "达标";
            case FAIL -> "未达标";
            case NOT_VERIFIED -> "未采集（未验证）";
        };
    }

    /** 门禁表格的一行（Markdown）。 */
    public static String row(String name, String threshold, CoverageSample sample) {
        return "| " + name + " | " + threshold + " | " + measuredText(sample)
                + " | " + verdictText(judge(sample, thresholdOf(name))) + " |";
    }

    /** 表格的表头与分隔行。 */
    public static String tableHeader() {
        return "| 门禁项 | 阈值 | 实测 | 结论 |\n| --- | --- | --- | --- |";
    }

    /**
     * 覆盖率数字的<b>自然语言</b>描述（供 prompt 与页面共用）。
     *
     * <p>不写 0%，是因为这句话会被模型直接引用进报告正文；写 0% 等于替模型
     * 把「没测」说成「测了是 0」。</p>
     */
    public static String promptText(CoverageSample sample) {
        return sample == null || !sample.collected() ? "未采集" : sample.percent() + "%";
    }

    /**
     * 是否「一项都没采到」这类需要额外说明的情况。
     *
     * <p>调用方只传<b>参与判定</b>的采样：v3.2 起接口覆盖率未接入，传它进来会让判断恒为真
     * （「未采集」成了常真条件，那条说明就变成了无信息的噪音）。</p>
     */
    public static boolean anyNotCollected(CoverageSample... samples) {
        for (CoverageSample s : samples) {
            if (s == null || !s.collected()) {
                return true;
            }
        }
        return false;
    }

    /** 是否出现未达标（未采集不算）。 */
    public static boolean anyFail(CoverageSample... samples) {
        for (CoverageSample s : samples) {
            if (judge(s, 0.0) == Verdict.FAIL) {
                return true;
            }
        }
        return false;
    }

    /** 保留一位小数。 */
    public static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    /** 按门禁项名字找阈值；未知名字返回 0（不会误判为达标）。 */
    private static double thresholdOf(String name) {
        if (name == null) {
            return 0.0;
        }
        if (name.contains("行覆盖率")) {
            return LINE_THRESHOLD;
        }
        if (name.contains("分支覆盖率")) {
            return BRANCH_THRESHOLD;
        }
        return API_THRESHOLD;
    }
}
