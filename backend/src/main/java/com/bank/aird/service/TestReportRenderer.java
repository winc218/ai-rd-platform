package com.bank.aird.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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
 * <ul>
 *   <li><b>未采集</b>：平台<b>有</b>采集通道，这一次没拿到数据。覆盖率三项、以及
 *       <b>v3.1 起的用例通过率</b>都属此类——报告接收链路（{@code TestReportIngestService}）
 *       就是那条通道。</li>
 *   <li><b>未接入（平台无采集通道）</b>：平台<b>压根没有</b>这条通道。目前只剩
 *       「代码评审 Blocker/Critical」一项：全仓没有任何地方采集这个计数。</li>
 * </ul>
 * <p>把后者写成「未采集」，等于把「世界上没有这个数据」伪装成「这一次没记录」——
 * 读者会以为系统试过了、下次补齐就行，于是永远等一个不会发生的事。</p>
 *
 * <h3>结论句只说它真判过的范围（AC-38 ②）</h3>
 * <p>表里永远有一项未接入（代码评审），所以「全部质量门禁通过」这类全称断言在这张表上
 * <b>不成立</b>。结论点名「哪几项判过、哪一项没接入」，把「要不要提测」交回给人。</p>
 */
public final class TestReportRenderer {

    /**
     * 平台没有采集通道的门禁项统一写法。
     *
     * <p>字形上必须与「未采集」可区分：两者混用时，读者无法判断该等一次重跑还是根本等不到。</p>
     */
    public static final String NOT_INTEGRATED = "未接入（平台无采集通道）";

    /**
     * 用例通过率有通道、这次没拿到时的写法。
     *
     * <p>v3.1 之前这里写的是「未接入」，因为平台确实没有接收报告的通路。现在通路有了
     * （人工上传 jacoco/surefire），继续写「未接入」就成了新的假话——所以改成「未采集」
     * 并说明在等哪份文件，让人知道下一步该做什么。</p>
     */
    public static final String PASS_RATE_NOT_COLLECTED = "未采集（尚未收到 surefire/junit 报告）";

    /**
     * 代码评审 Blocker/Critical 行。
     *
     * <p><b>实测列写 {@code —} 而不是 {@code 0}</b>：全仓没有任何地方采集 Blocker/Critical 计数
     * （原先这里硬写「0 | 0 | 达标」，即"我们查过，一个都没有"）。没有通道就写不出实测值，
     * 写 0 等于替一次没发生的检查做了保证——与门上写「已消毒」但根本没进去过是同型的假话。</p>
     */
    private static final String CODE_REVIEW_ROW =
            "| 代码评审 Blocker/Critical | = 0 | — | " + NOT_INTEGRATED + " |";

    /**
     * 接口覆盖率行（v3.2：本期未接入）。
     *
     * <p>为什么不写「未采集（尚未收到 surefire/junit 报告）」：那句话的意思是「再传一份报告就有了」，
     * 而事实是<b>平台没有这条通道</b>——接口覆盖率需要「用例 ↔ 接口清单」映射，jacoco 给行/分支、
     * surefire 给用例结果，两者都不含「哪些接口被测过」。客户 2026-11-15 拍板「本期不做」，
     * ⑦ 门禁随之降级为「接口用例无阻断失败」（见 {@code StageGate}）。</p>
     *
     * <p>阈值列写 {@code —} 而不是 {@code = 100%}：一个不参与判定的项摆出阈值，读者会以为它被判过。</p>
     */
    public static final String API_COVERAGE_ROW =
            "| 接口测试覆盖率 | — | — | " + NOT_INTEGRATED + " |";

    /**
     * 「自证」来源提示：<b>只在</b> {@code selfDeclared} 时输出。
     *
     * <p>此时 {@code ownership=VERIFIED} 的来路是「平台没有该需求的提交记录，被验 commit 取自上传人
     * 声明」——比对的两边同源，结论恒真。数字是真的（报告确实这么写），但它<a>没有外部锚点</a>。
     * 不标出来，看报告的人只会读到「三项均达标、已采集」（{@code 26-证据分级} §5.2：
     * 每个数字旁必须有来源标签）。</p>
     *
     * <p>反向也要守住：{@code selfDeclared == false} 时一个字段都不输出。加一句「来源：平台比对通过」
     * 会把「没有自证」说成「验证过」——这条通道只负责揭短，不负责背书。</p>
     */
    public static final String SELF_DECLARED_NOTICE =
            "> **读数来源：外部报告（自证）。** 平台无该需求的提交记录，本次按上传人声明的 commit 记账。"
                    + "这些数字证明「报告自称对应某次提交」，**不证明**该提交就是待验代码；"
                    + "门禁据此放行时，放行者需自行确认提交来源。";

    private TestReportRenderer() {
    }

    /**
     * 渲染平台报告主体：概述 + 门禁表 + 统计 + 结论。
     *
     * @param title        需求标题（可空）
     * @param code         需求编号（可空）
     * @param totalStories 用户故事数
     * @param cov          覆盖率与用例统计（唯一来源：{@link CoverageAggregator}）
     */
    public static String render(String title, String code, int totalStories, CoverageSummary cov) {
        CoverageSample line = cov == null ? CoverageSample.notCollected() : cov.line();
        CoverageSample branch = cov == null ? CoverageSample.notCollected() : cov.branch();
        CoverageSample passRate = cov == null ? CoverageSample.notCollected() : cov.passRate();
        int totalCases = cov == null ? 0 : cov.totalCases();
        int failedCases = cov == null ? 0 : cov.failedCases();

        CoverageGate.Verdict lineV = CoverageGate.judge(line, CoverageGate.LINE_THRESHOLD);
        CoverageGate.Verdict branchV = CoverageGate.judge(branch, CoverageGate.BRANCH_THRESHOLD);

        // v3.2：接口覆盖率不再是判定项，所以它**不进**这两个集合。
        // 若把它算进「未采集」，⑧ 报告会永远带一句「有门禁项未采集 → 不能判定」，
        // 而真实原因是平台没有这条通道——那是「未接入」，不是「这一次没拿到」。
        boolean anyCoverageNotCollected = CoverageGate.anyNotCollected(line, branch);
        boolean anyCoverageFail = lineV == CoverageGate.Verdict.FAIL
                || branchV == CoverageGate.Verdict.FAIL;
        boolean testsFailed = passRate.collected() && failedCases > 0;

        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(title == null ? "测试报告" : title).append(" 测试报告\n\n")
                .append("## 一、测试概述\n")
                .append("本报告覆盖需求「").append(code == null ? "" : code).append("」全部 ")
                .append(totalStories).append(" 个用户故事的单元测试与接口测试执行结果。\n\n");

        if (anyCoverageNotCollected) {
            sb.append("> 说明：本次有门禁项**未采集到执行结果**（表中标注「未采集」），")
                    .append("这些项既不判为达标也不判为未达标——没有数据不等于没通过。")
                    .append("要得到可判定的门禁结论，需先上传本阶段对应的报告")
                    .append("（⑥：jacoco.xml + TEST-*.xml）。\n\n");
        }

        if (cov != null && cov.selfDeclared()) {
            // 放在门禁表<b>之前</b>：读者先知道「这些数字的来源」，再看数字。
            // 放在表后或结论里，等于让人先读完结论再知道结论没有外部锚点。
            sb.append(SELF_DECLARED_NOTICE).append("\n\n");
        }

        sb.append("## 二、质量门禁结果\n")
                .append("> 本表数值与结论由平台按执行结果计算，不由模型生成。\n\n")
                .append(CoverageGate.tableHeader()).append("\n")
                .append(CoverageGate.row("单元测试行覆盖率", "≥ 90%", line)).append("\n")
                .append(CoverageGate.row("单元测试分支覆盖率", "= 100%", branch)).append("\n")
                .append(API_COVERAGE_ROW).append("\n")
                .append(CODE_REVIEW_ROW).append("\n\n")
                .append("## 三、执行统计\n")
                .append("- 用户故事数：").append(totalStories).append("\n")
                .append("- 测试用例总数：").append(totalCases).append("\n")
                .append("- 用例通过率：").append(passRateText(passRate, failedCases)).append("\n\n")
                .append("## 四、结论\n")
                .append(conclusionOf(anyCoverageFail, testsFailed, anyCoverageNotCollected,
                        passRate, failedCases, cov != null && cov.apiEvidenceUsable()));

        return sb.toString();
    }

    /** 通过率文案：采到写数值与失败数，没采到写「未采集」并说明在等哪份文件。 */
    private static String passRateText(CoverageSample passRate, int failedCases) {
        if (!passRate.collected()) {
            return PASS_RATE_NOT_COLLECTED;
        }
        return String.format(Locale.ROOT, "%.2f%%", passRate.percent())
                + "（" + failedCases + " 条失败）";
    }

    /**
     * 平台结论。
     *
     * <p>每种组合各有各的话，不能合并：①有用例失败 → 先修用例；②覆盖率未达标 → 先补测试；
     * ③覆盖率没采到 → 缺数据，<b>不构成通过</b>；④都判过且达标 → <b>只说判过的那几项</b>，
     * 并点名两项「没有通道」的（接口覆盖率、代码评审）。</p>
     *
     * <p>v3.2：不再写「三项均达标」——接口覆盖率本期未接入，把它算进「均达标」等于替一个
     * 从未判定过的项做保证；把它算进「未采集」又会让结论永远停在「不能判定」。</p>
     *
     * <p>另：⑦ 的报告是否收到，与上面几种组合<b>正交</b>——无论结论是失败、未达标还是达标，
     * 「⑦ 没有可判定报告」都是必须单独说出口的事实，所以这里统一追加一句，而不是塞进某个分支。</p>
     */
    static String conclusionOf(boolean anyCoverageFail, boolean testsFailed,
                               boolean anyCoverageNotCollected,
                               CoverageSample passRate, int failedCases,
                               boolean apiEvidenceUsable) {
        return conclusionBase(anyCoverageFail, testsFailed, anyCoverageNotCollected, passRate, failedCases)
                + apiReportNote(apiEvidenceUsable);
    }

    /**
     * ⑦ 报告缺失时的说明；收到报告时返回空串（一个字都不加）。
     *
     * <p>措辞必须与「接口覆盖率未接入」区分开：覆盖率是<b>没有通道</b>（未接入），报告是
     * <b>这次没交</b>（未收到）。两个词同时出现在同一份结论里，混用会让读者以为 ⑦ 的问题
     * 也是「平台没通道」，从而永远不去补那份报告。</p>
     */
    private static String apiReportNote(boolean apiEvidenceUsable) {
        if (apiEvidenceUsable) {
            return "";
        }
        return "⑦ **未收到可判定**的接口用例执行结果（未上传、或已上传但未通过校验/不含用例），该项未判定；"
                + "报告缺失或不成立 ≠ 测试没通过，也 ≠ 通过。"
                + "补交一份校验通过且至少含 1 条用例的 ⑦ 报告后可重新判定。\n";
    }

    private static String conclusionBase(boolean anyCoverageFail, boolean testsFailed,
                                         boolean anyCoverageNotCollected,
                                         CoverageSample passRate, int failedCases) {
        if (testsFailed) {
            return "存在失败的测试用例（" + failedCases + " 条，通过率 "
                    + String.format(Locale.ROOT, "%.2f%%", passRate.percent())
                    + "），暂不建议进入提测环节；请先修复失败用例后重新上传报告。\n";
        }
        if (anyCoverageFail) {
            return "存在未达标的质量门禁，暂不建议进入提测环节；请先补齐未达标项后重新上传报告。\n";
        }
        if (anyCoverageNotCollected) {
            return "本报告存在未采集的门禁项，**不能判定为通过**。"
                    + "已知项未见不达标，但缺数据的项需补齐执行结果后重新生成报告。\n";
        }
        // 不再写「全部质量门禁通过」：表里有两项从未判定（接口覆盖率、代码评审），
        // 那句话会把它们一起算进通过。
        List<String> judged = new ArrayList<>(List.of("单元测试行覆盖率", "单元测试分支覆盖率"));
        StringBuilder sb = new StringBuilder("已判定的");
        if (passRate.collected()) {
            judged.add("用例通过率");
            sb.append("三项");
        } else {
            sb.append("两项");
        }
        sb.append("（").append(String.join("、", judged)).append("）均达标");
        if (passRate.collected()) {
            sb.append("，用例通过率 ").append(String.format(Locale.ROOT, "%.2f%%", passRate.percent()));
        }
        // 两个「没有通道」的项必须逐个点名：只说「不构成全量通过」而不说是哪两项，
        // 读者仍然不知道缺口在哪。
        sb.append("。接口测试覆盖率**本期未接入**（平台无采集通道，需「用例 ↔ 接口清单」映射），"
                        + "不参与判定；代码评审 Blocker/Critical 为 ").append(NOT_INTEGRATED)
                .append("。**本结论不覆盖这两项**，不构成全量通过；")
                .append("是否进入提测环节由人工据此判断。\n");
        return sb.toString();
    }
}
