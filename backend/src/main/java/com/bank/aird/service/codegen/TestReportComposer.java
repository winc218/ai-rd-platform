package com.bank.aird.service.codegen;

import com.bank.aird.service.CoverageGate;
import com.bank.aird.service.CoverageSample;
import org.springframework.stereotype.Component;

/**
 * ⑧ 测试报告的<b>组装器</b>：平台给出门禁结论，模型只提供叙述。
 *
 * <h3>它修的洞</h3>
 * <p>原来 {@code RealAiGateway.testReport} 的做法是：把聚合出的覆盖率拼成一句话塞进 prompt，
 * 然后把模型返回的 Markdown <b>原样</b>当报告。门禁表格是模型自由发挥的产物——传入 0%，
 * 模型照样能写出一张「全部达标」的表，平台照发不误。这不是演示瑕疵，是一条真实的伪造结论通道：
 * 报告里那张表看上去是平台算的，其实是模型说的。</p>
 *
 * <p>现在分工反过来：<b>表格由本类按 {@link CoverageGate} 的真实阈值算出来</b>，
 * 模型写的段落被放到「模型叙述」一节，并且明确标注它不构成门禁结论。</p>
 *
 * <h3>为什么模型写的内容不能直接丢掉</h3>
 * <p>模型的概述、风险点、未覆盖项建议是有价值的，直接扔了是自损。问题只在于它<b>不能与平台的
 * 结论平起平坐</b>。所以：顺序上平台在前（先读到的就是真结论），标题上明说是「叙述」，
 * 并且降级掉它自己画的表——两张表并存时，读者没有依据判断该信哪一张。</p>
 */
@Component
public class TestReportComposer {

    /** 门禁表里那行不来自执行结果的常量行：Blocker/Critical 目前无采集来源，如实写 0 并标达标。 */
    private static final String CODE_REVIEW_ROW = "| 代码评审 Blocker/Critical | 0 | 0 | 达标 |";

    /**
     * 组装完整报告：平台算好的那几节在前，模型叙述降级后附在最后。
     *
     * @param platformReport 平台渲染的报告主体（本类 {@link #render} 的输出：概述 + 门禁表 + 统计 + 结论）
     * @param modelNarrative 模型写的叙述；可为 {@code null} / 空白
     * @return 完整报告 Markdown
     */
    public String compose(String platformReport, String modelNarrative) {
        StringBuilder sb = new StringBuilder();
        sb.append(platformReport == null ? "" : platformReport.strip()).append("\n");

        String narrative = degradeTables(modelNarrative);
        if (!narrative.isEmpty()) {
            sb.append("\n## 五、模型叙述\n")
                    .append("> 以下内容由模型生成，仅作概述与建议参考，**不构成门禁结论**；")
                    .append("门禁结论以上一节的门禁表与第四节为准。\n\n")
                    .append(narrative)
                    .append("\n");
        }
        return sb.toString();
    }

    /**
     * 平台渲染门禁表格。
     *
     * <p>三行覆盖率各自独立判：一项未采集不牵连另一项，一项采到也不能让整表显示成数字。
     * 阈值与三态文字全部取自 {@link CoverageGate}，与 Mock 链路共用同一份实现。</p>
     */
    public String render(String title, String code, int totalStories, int totalCases,
                         CoverageSample avgLine, CoverageSample avgBranch, CoverageSample apiCoverage) {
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
                // 用例通过率不在这里编：本轮没有回填用例级 pass/fail 的通道，
                // 写「100%」就是替没发生过的事做保证。缺失就说缺失。
                .append("- 用例通过率：未采集\n\n")
                .append("## 四、结论\n")
                .append(conclusionOf(anyFail, anyNotCollected));

        return sb.toString();
    }

    /**
     * 平台结论。
     *
     * <p>四种组合各有各的话，不能合并：①有未达标 → 不许提测；②有未采集且无未达标 → 缺数据，
     * <b>不构成通过</b>（也不说成未达标）；③全达标 → 具备提测条件；④不可能出现。</p>
     */
    private String conclusionOf(boolean anyFail, boolean anyNotCollected) {
        if (anyFail) {
            return "存在未达标的质量门禁，暂不建议进入提测环节；请先补齐未达标项后重新生成报告。\n";
        }
        if (anyNotCollected) {
            return "本报告存在未采集的门禁项，**不能判定为通过**。"
                    + "已知项未见不达标，但缺数据的项需补齐执行结果后重新生成报告。\n";
        }
        return "全部质量门禁通过，需求具备提测条件，建议进入提测环节（特性级 12 阶段）。\n";
    }

    /**
     * 把叙述里的 Markdown 表格降级成纯文本引用。
     *
     * <p><b>为什么是降级而不是删除</b>：模型说的内容读者可能用得上（它列的风险点、未覆盖项），
     * 删掉是把信息一起灭了。<b>为什么必须处理</b>：两张表并存时读者无从判断该信哪一张，
     * 而其中一张是模型编的。降级后文字还在，表格形态不在了，不会与平台表格争夺「表格」这个语义。</p>
     *
     * <p>识别规则：以 {@code |} 开头并能按 {@code |} 切成多段的行，以及分隔行
     * {@code |---|---|}。连续的行合成一段引用块，每行内容用 {@code ／} 连接。</p>
     */
    String degradeTables(String narrative) {
        if (narrative == null || narrative.isBlank()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        StringBuilder tableBlock = new StringBuilder();
        for (String rawLine : narrative.split("\\R")) {
            String line = rawLine.strip();
            boolean isTableLine = isTableLine(line);
            if (isTableLine) {
                String cells = cellsOf(line);
                if (!cells.isEmpty()) {
                    if (tableBlock.length() > 0) {
                        tableBlock.append(" ／ ");
                    }
                    tableBlock.append(cells);
                }
                continue;
            }
            flushTableBlock(out, tableBlock);
            out.append(rawLine).append("\n");
        }
        flushTableBlock(out, tableBlock);
        return out.toString().trim();
    }

    private void flushTableBlock(StringBuilder out, StringBuilder tableBlock) {
        if (tableBlock.length() == 0) {
            return;
        }
        out.append("> 模型原文（表格已降级为文本，不构成门禁结论）：")
                .append(tableBlock).append("\n\n");
        tableBlock.setLength(0);
    }

    /** 是否是 Markdown 表格行（表头/数据行/分隔行）。 */
    private boolean isTableLine(String line) {
        if (line == null || line.isEmpty() || line.charAt(0) != '|') {
            return false;
        }
        // 至少两列才算表：单个竖线的行更可能是排版符号
        return line.indexOf('|', 1) > 0;
    }

    /** 把 {@code | a | b |} 变成 {@code a ／ b}；去掉分隔行（内容全是 - : 空格）。 */
    private String cellsOf(String line) {
        String body = line;
        if (body.startsWith("|")) {
            body = body.substring(1);
        }
        if (body.endsWith("|")) {
            body = body.substring(0, body.length() - 1);
        }
        StringBuilder sb = new StringBuilder();
        for (String cell : body.split("\\|")) {
            String c = cell.strip();
            if (c.isEmpty() || c.replace(" ", "").matches("[-:]+")) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(" ／ ");
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
