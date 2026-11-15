package com.bank.aird.service;

/**
 * ⑧ 测试报告正文的<b>唯一渲染处</b>：Mock 链路与真实链路都从这里出字。
 *
 * <h3>为什么要独立成类（而不是各写各的）</h3>
 * <p>原来这段正文在 {@code MockAiService} 与 {@code TestReportComposer} 里各存一份，靠两段
 * 注释互相提醒「口径要一致」。注释管不住人：AC-38 那两条硬编码（「用例通过率：未采集」）就是
 * 这么来的——一处改了、另一处忘了，同一个需求的两份报告给出两个说法。现在只有一份实现，
 * 「两处逐字相同」不再需要断言维持，它在结构上就成立。</p>
 *
 * <h3>「未采集」与「未接入」必须分开（AC-38 ①）</h3>
 * <p>这两个词以前混用，但它们是两件事：</p>
 * <ul>
 *   <li><b>未采集</b>：平台<b>有</b>采集通道，这一次没拿到数据（覆盖率三项就是这种）。</li>
 *   <li><b>未接入（平台无采集通道）</b>：平台<b>压根没有</b>这条通道。用例通过率与
 *       代码评审 Blocker/Critical 属此类——全仓没有 {@code PASS_RATE} 阈值，
 *       也没有任何地方采集 Blocker/Critical 计数。</li>
 * </ul>
 * <p>把后者写成「未采集」，等于把「世界上没有这个数据」伪装成「这一次没记录」——
 * 读者会以为系统试过了、下次补齐就行，于是永远等一个不会发生的事。</p>
 *
 * <h3>结论句只说它真判过的范围（AC-38 ②）</h3>
 * <p>表里永远存在两项未接入，所以「全部质量门禁通过」这类全称断言在这张表上<b>不成立</b>：
 * 它把两项从未判定过的项一起算进了「通过」。结论改为点名「哪三项判过、哪两项没接入」，
 * 把「要不要提测」交回给人——这不是把责任推掉，是不替人做他没授权的判断。</p>
 */
public final class TestReportRenderer {

    /**
     * 平台没有采集通道的门禁项统一写法。
     *
     * <p>字形上必须与「未采集」可区分：两者混用时，读者无法判断该等一次重跑还是根本等不到。</p>
     */
    public static final String NOT_INTEGRATED = "未接入（平台无采集通道）";

    /**
     * 代码评审 Blocker/Critical 行。
     *
     * <p><b>实测列写 {@code —} 而不是 {@code 0}</b>：全仓没有任何地方采集 Blocker/Critical 计数
     * （原先这里硬写「0 | 0 | 达标」，即"我们查过，一个都没有"）。没有通道就写不出实测值，
     * 写 0 等于替一次没发生的检查做了保证——与门上写「已消毒」但根本没进去过是同型的假话。</p>
     */
    private static final String CODE_REVIEW_ROW =
            "| 代码评审 Blocker/Critical | 0 | — | " + NOT_INTEGRATED + " |";

    /** 表里始终未接入的项（用于结论句点名，两处必须同步增删）。 */
    private static final String UNDECIDED_ITEMS = "用例通过率、代码评审 Blocker/Critical";

    private TestReportRenderer() {
    }

    /**
     * 渲染平台报告主体：概述 + 门禁表 + 统计 + 结论。
     *
     * @param title        需求标题（可空）
     * @param code         需求编号（可空）
     * @param totalStories 用户故事数
     * @param totalCases   测试用例总数
     * @param avgLine      单元测试行覆盖率（未采集时传 null 或未采集样本）
     * @param avgBranch    单元测试分支覆盖率
     * @param apiCoverage  接口测试覆盖率
     */
    public static String render(String title, String code, int totalStories, int totalCases,
                                CoverageSample avgLine, CoverageSample avgBranch,
                                CoverageSample apiCoverage) {
        CoverageGate.Verdict lineV = CoverageGate.judge(avgLine, CoverageGate.LINE_THRESHOLD);
        CoverageGate.Verdict branchV = CoverageGate.judge(avgBranch, CoverageGate.BRANCH_THRESHOLD);
        CoverageGate.Verdict apiV = CoverageGate.judge(apiCoverage, CoverageGate.API_THRESHOLD);

        boolean anyNotCollected = CoverageGate.anyNotCollected(avgLine, avgBranch, apiCoverage);
        boolean anyFail = lineV == CoverageGate.Verdict.FAIL
                || branchV == CoverageGate.Verdict.FAIL
                || apiV == CoverageGate.Verdict.FAIL;

        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(title == null ? "测试报告" : title).append(" 测试报告\n\n")
                .append("## 一、测试概述\n")
                .append("本报告覆盖需求「").append(code == null ? "" : code).append("」全部 ")
                .append(totalStories).append(" 个用户故事的单元测试与接口测试执行结果。\n\n");

        if (anyNotCollected) {
            sb.append("> 说明：本次有门禁项**未采集到执行结果**（表中标注「未采集」），")
                    .append("这些项既不判为达标也不判为未达标——没有数据不等于没通过。")
                    .append("若要得到可判定的门禁结论，请先完成 ⑤⑥⑦ 的真实执行并把结果回填。\n\n");
        }

        sb.append("## 二、质量门禁结果\n")
                .append("> 本表数值与结论由平台按执行结果计算，不由模型生成。\n\n")
                .append(CoverageGate.tableHeader()).append("\n")
                .append(CoverageGate.row("单元测试行覆盖率", "≥ 90%", avgLine)).append("\n")
                .append(CoverageGate.row("单元测试分支覆盖率", "= 100%", avgBranch)).append("\n")
                .append(CoverageGate.row("接口测试覆盖率", "= 100%", apiCoverage)).append("\n")
                .append(CODE_REVIEW_ROW).append("\n\n")
                .append("## 三、执行统计\n")
                .append("- 用户故事数：").append(totalStories).append("\n")
                .append("- 测试用例总数：").append(totalCases).append("\n")
                // 不是「未采集」而是「未接入」：平台没有用例级 pass/fail 的回填通道。
                .append("- 用例通过率：").append(NOT_INTEGRATED).append("\n\n")
                .append("## 四、结论\n")
                .append(conclusionOf(anyFail, anyNotCollected));

        return sb.toString();
    }

    /**
     * 平台结论。
     *
     * <p>四种组合各有各的话，不能合并：①有未达标 → 不许提测；②有未采集且无未达标 → 缺数据，
     * <b>不构成通过</b>（也不说成未达标）；③三项覆盖率全达标 → <b>只说这三项达标</b>，
     * 并点名两项未接入；④不可能出现（未采集优先于达标）。</p>
     */
    static String conclusionOf(boolean anyFail, boolean anyNotCollected) {
        if (anyFail) {
            return "存在未达标的质量门禁，暂不建议进入提测环节；请先补齐未达标项后重新生成报告。\n";
        }
        if (anyNotCollected) {
            return "本报告存在未采集的门禁项，**不能判定为通过**。"
                    + "已知项未见不达标，但缺数据的项需补齐执行结果后重新生成报告。\n";
        }
        // 不再写「全部质量门禁通过」：表里永远有两项未接入，那句话把它们一起算进了通过。
        return "已判定的三项覆盖率门禁（单元测试行覆盖率、单元测试分支覆盖率、接口测试覆盖率）均达标。"
                + UNDECIDED_ITEMS + " 两项为 " + NOT_INTEGRATED + "，**本结论不覆盖这两项**，"
                + "不构成全量通过；是否进入提测环节由人工据此判断。\n";
    }
}
