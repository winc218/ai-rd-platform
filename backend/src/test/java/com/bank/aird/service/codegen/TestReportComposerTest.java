package com.bank.aird.service.codegen;

import com.bank.aird.service.CoverageSummary;
import com.bank.aird.service.CoverageSample;
import com.bank.aird.service.TestReportRenderer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ⑧ 门禁表格所有权：<b>数值与结论由平台算，模型只写叙述</b>。
 *
 * <p><b>修的洞</b>：{@code RealAiGateway.testReport} 原来把聚合出的覆盖率当文本塞进 prompt，
 * 再把模型写的 Markdown <b>原样</b>当报告。于是门禁表格是模型自由发挥的——传入 0%，
 * 模型照样能写出一张「全部达标」的表，平台照发。这是代码里真实存在的伪造结论通道。</p>
 *
 * <p>本类钉死四条：</p>
 * <ol>
 *   <li><b>模型的结论不能覆盖平台的结论</b>（最重要的一条）；</li>
 *   <li>表格数值逐项等于传入值，不是模型复述的近似值；</li>
 *   <li>未采集渲染成「未采集（未验证）」，<b>绝不落成 0</b>——没测既不是达标也不是未达标；</li>
 *   <li>模型叙述里就算自己写了一张 Markdown 表，也不许与平台表格并存（两张表必然打架）。</li>
 * </ol>
 */
class TestReportComposerTest {

    private final TestReportComposer composer = new TestReportComposer();

    private String report(CoverageSample line, CoverageSample branch, CoverageSample api,
                          String narrative) {
        return composer.compose(
                composer.render("个人理财产品线上申购", "REQ-T1", 3, new CoverageSummary(line, branch, api, 30)),
                narrative);
    }

    // ---------- 1. 模型的结论不能覆盖平台的结论（最关键） ----------

    @Test
    void 传入全0_模型说全部达标_最终结论仍为未达标() {
        String md = report(CoverageSample.of(0.0), CoverageSample.of(0.0), CoverageSample.of(0.0),
                "全部质量门禁通过，各覆盖率均为 100%，建议立即提测。");

        String conclusion = sectionOf(md, "## 四、结论");
        assertFalse(conclusion.contains("全部质量门禁通过"),
                "平台算出来是未达标，模型说通过也不能通过。结论段实际：" + conclusion);
        assertFalse(conclusion.contains("建议立即提测"),
                "模型的建议不得被当成平台结论搬运进结论段");
        assertTrue(conclusion.contains("未达标"),
                "三态全是 0% 且已采集 → 平台结论必须是未达标。实际：" + conclusion);

        // 模型原话可以留在叙述里，但必须被标成「不构成门禁结论」
        assertTrue(md.contains("模型叙述"), "叙述段要有独立的标题");
        assertTrue(md.contains("不构成门禁结论"),
                "叙述段要明确声明它不能替代平台结论，否则读者照样会被带跑");
    }

    // ---------- 2. 数值逐项等于传入值 ----------

    @Test
    void 表格数值逐项等于传入值() {
        String md = report(CoverageSample.of(93.5), CoverageSample.of(100.0), CoverageSample.of(88.0),
                "概述。");

        assertTrue(md.contains("| 单元测试行覆盖率 | ≥ 90% | 93.5% | 达标 |"), "行覆盖率行不符：\n" + md);
        assertTrue(md.contains("| 单元测试分支覆盖率 | = 100% | 100.0% | 达标 |"), "分支覆盖率行不符：\n" + md);
        // v3.2：接口覆盖率本期未接入，行内容改为「未接入（平台无采集通道）」。
        // 原断言是「| 接口测试覆盖率 | = 100% | 88.0% | 未达标 |」——那要求平台判一个它根本采不到的指标；
        // 客户 2026-11-15 拍板「本期不做」，⑦ 门禁随之降级（见 StageGate）。
        assertTrue(md.contains(TestReportRenderer.API_COVERAGE_ROW), "接口覆盖率行应为「未接入」：\n" + md);
        assertFalse(md.contains("| 接口测试覆盖率 | = 100% |"), "接口覆盖率不再是判定项，不该再摆阈值：\n" + md);
        // 字面量钉住整串（照抄代码评审行的手法）：只引用常量的话，改常量文案不会有任何测试变红，
        // 而这一笔的主题就是「平台不能声称自己没做过的事」——文案就是产品。
        assertTrue(md.contains("| 接口测试覆盖率 | — | — | 未接入（平台无采集通道） |"),
                "接口覆盖率行必须与这句话逐字一致，改了文案就要有人重新判断它是否还诚实：\n" + md);
    }

    // ---------- 3. 未采集不显示 0 ----------

    @Test
    void 未采集项渲染为未采集未验证_不显示0() {
        String md = report(CoverageSample.notCollected(), CoverageSample.notCollected(),
                CoverageSample.notCollected(), "概述。");

        assertFalse(md.contains("0.0%"),
                "没采集到时不得出现 0.0%——那会被读成「实测 0%」。实际：\n" + md);
        int rows = 0;
        for (String line : md.split("\\R")) {
            // 只数「参与判定」的两行（行 / 分支）。接口覆盖率本期未接入（v3.2），
            // 它的行固定是「未接入（平台无采集通道）」，下面单独断言，不混进「未采集」的判据里。
            if (line.startsWith("| 单元测试")) {
                rows++;
                assertTrue(line.endsWith("未采集（未验证） |"),
                        "未采集的门禁行结论列必须是「未采集（未验证）」，实际：" + line);
                assertTrue(line.contains("| 未采集 |"),
                        "实测列要写「未采集」而不是数字，实际：" + line);
            }
        }
        assertEquals(2, rows, "参与判定的两行覆盖率门禁都要渲染出来，缺一行就是漏项");

        // 接口覆盖率行仍在场，但口径是「未接入」：它不是「这次没采到」，是平台没有这条通道。
        assertTrue(md.contains(TestReportRenderer.API_COVERAGE_ROW),
                "接口覆盖率行要在场且写明「未接入」，实际：\n" + md);
    }

    // ---------- 4. 模型叙述里的 Markdown 表格必须降级 ----------

    @Test
    void 模型叙述里若含markdown表格_被剥离或降级为引用() {
        String narrative = "以下是模型自己算的表：\n\n"
                + "| 门禁项 | 实测 | 结论 |\n"
                + "| --- | --- | --- |\n"
                + "| 行覆盖率 | 100% | 达标 |\n"
                + "| 分支覆盖率 | 100% | 达标 |\n";
        String md = report(CoverageSample.of(0.0), CoverageSample.of(0.0), CoverageSample.of(0.0),
                narrative);

        String modelPart = sectionOf(md, "## 五、模型叙述");
        assertFalse(modelPart.contains("| 门禁项 | 实测 | 结论 |"),
                "模型自己写的表头必须降级，不能原样留着。实际：\n" + modelPart);
        assertTrue(modelPart.contains("100%"),
                "降级是「改成纯文本引用」，不是把模型说的内容删掉——读者仍要知道它说过什么");
    }

    @Test
    void 模型叙述里含markdown表格_不得与平台表格并存() {
        String narrative = "| 门禁项 | 阈值 | 实测 | 结论 |\n"
                + "| --- | --- | --- | --- |\n"
                + "| 单元测试行覆盖率 | ≥ 90% | 100% | 达标 |\n";
        String md = report(CoverageSample.of(0.0), CoverageSample.of(0.0), CoverageSample.of(0.0),
                narrative);

        // 全篇只允许平台那一张表：分隔行只出现一次
        int separators = 0;
        for (String line : md.split("\\R")) {
            if (line.replace(" ", "").matches("\\|[-:]+\\|([-:]+\\|)+")) {
                separators++;
            }
        }
        assertEquals(1, separators,
                "报告里只能有平台的一张门禁表；出现两张读者无法判断该信哪个。实际：\n" + md);
    }

    // ---------- 5. 叙述为空仍然有完整表格 ----------

    @Test
    void 模型叙述为空_报告仍有完整门禁表格() {
        for (String narrative : new String[]{null, "", "   \n  "}) {
            String md = report(CoverageSample.of(95.0), CoverageSample.of(100.0),
                    CoverageSample.of(100.0), narrative);

            assertTrue(md.contains("| 门禁项 | 阈值 | 实测 | 结论 |"), "表头缺失（叙述=" + narrative + "）");
            assertTrue(md.contains("| 单元测试行覆盖率 | ≥ 90% | 95.0% | 达标 |"), "行覆盖率行缺失");
            // v3.2：接口覆盖率本期未接入。原断言是「| 接口测试覆盖率 | = 100% | 100.0% | 达标 |」，
            // 即要求表格宣称「接口覆盖率被判过且达标」——那是替一个没有采集通道的项做保证。
            assertTrue(md.contains(TestReportRenderer.API_COVERAGE_ROW),
                    "接口覆盖率行缺失，或仍宣称被判过：" + md);
            // 这一行原来钉的是「0 | 0 | 达标」——而全仓没有任何地方采集 Blocker/Critical 计数，
            // 那三个字等于宣称「查过了，一个都没有」。AC-38 之后改为如实写「未接入（平台无采集通道）」，
            // 断言随之改成新形态：**仍然要求这一行在场**，只是不许再替没发生的检查做保证。
            assertTrue(md.contains("| 代码评审 Blocker/Critical | = 0 | — | 未接入（平台无采集通道） |"),
                    "代码评审行缺失，或仍宣称已采集过");
            assertTrue(md.contains("## 四、结论"), "叙述为空时平台结论更要完整");
        }
    }

    // ---------- 辅助 ----------

    /** 取 markdown 中某个二级标题到下一个二级标题之间的内容。 */
    private String sectionOf(String markdown, String heading) {
        int start = markdown.indexOf(heading);
        if (start < 0) {
            return "";
        }
        int next = markdown.indexOf("\n## ", start + heading.length());
        return next < 0 ? markdown.substring(start) : markdown.substring(start, next);
    }
}
