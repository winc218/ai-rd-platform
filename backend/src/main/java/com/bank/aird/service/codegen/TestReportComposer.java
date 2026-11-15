package com.bank.aird.service.codegen;

import com.bank.aird.service.CoverageGate;
import com.bank.aird.service.CoverageSample;
import com.bank.aird.service.TestReportRenderer;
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
     * <p>正文渲染已抽到 {@link com.bank.aird.service.TestReportRenderer}——与 Mock 链路共用同一份
     * 实现。此前这里与 {@code MockAiService.generateTestReport} 各存一份正文，靠注释互相提醒
     * 「口径要一致」；注释管不住人，AC-38 那两条硬编码就是这么分叉出来的。</p>
     *
     * <p>本类保留的职责是<b>组装顺序</b>：平台结论在前、模型叙述降级在后。这个顺序是这一层
     * 特有的语义（谁先被读到、谁说「不构成门禁结论」），不该混进正文渲染里。</p>
     */
    public String render(String title, String code, int totalStories, int totalCases,
                         CoverageSample avgLine, CoverageSample avgBranch, CoverageSample apiCoverage) {
        return TestReportRenderer.render(title, code, totalStories, totalCases,
                avgLine, avgBranch, apiCoverage);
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
