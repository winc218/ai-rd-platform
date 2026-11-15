package com.bank.aird.service;

import com.bank.aird.service.CoverageSummary;
import com.bank.aird.entity.Requirement;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ⑧ 测试报告的质量门禁<b>三态</b>：读到数值 / 测了没过 / 没测。
 *
 * <p><b>修的洞</b>：{@code PipelineService.generateTestReport} 在无采样时把覆盖率落成 {@code 0.0}
 * （原注释写「如实表达没有执行结果」），但 {@code 0.0} 在下游只能被读成「测了，结果是 0%」。
 * 一个值承担两种含义，页面就把「没测」显示成「实测 0%」。</p>
 *
 * <p>本类钉死三件事，缺一条这个洞就还在：</p>
 * <ol>
 *   <li>没采集到时，报告正文<b>不得出现 {@code 0.0%}</b>，必须写「未采集」；</li>
 *   <li>没采集到时，门禁结论必须是「未采集」——<b>既不是「达标」也不是「未达标」</b>。
 *       写成「未达标」等于把「没测」判成「测了没过」，是另一种假结论；</li>
 *   <li>真的测了且是 0% 时，仍然要如实显示 0% 并判「未达标」——三态不能把真缺陷也放过。</li>
 * </ol>
 */
class TestReportCoverageThreeStateTest {

    private final MockAiService mockAiService = new MockAiService();

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(1L);
        r.setCode("REQ-T1");
        r.setTitle("覆盖率三态");
        return r;
    }

    // ---------- 第一态：读到数值 ----------

    @Test
    void collectedCoverageIsRenderedAsNumberAndJudgedByThreshold() {
        String md = mockAiService.generateTestReport(requirement(), 3, new CoverageSummary(CoverageSample.of(95.0), CoverageSample.of(100.0), CoverageSample.of(100.0), 30));

        assertTrue(md.contains("95.0%"), "采集到就显示真实数值");
        assertTrue(md.contains("达标"), "全部达阈值时结论为达标");
        // 断言落在门禁行上，而不是整篇 contains：报告别处（用例通过率）没有回填通道，
        // 它如实写「未采集」是对的，不该被这条断言误伤。
        for (String row : gateRows(md)) {
            assertFalse(row.contains("未采集"),
                    "三项都采集到时，门禁行不该出现「未采集」，实际：" + row);
        }
    }

    @Test
    void collectedZeroCoverageStillShowsZeroAndFails() {
        // 真测了、结果就是 0%——三态不能把真缺陷放过
        String md = mockAiService.generateTestReport(requirement(), 3, new CoverageSummary(CoverageSample.of(0.0), CoverageSample.of(0.0), CoverageSample.of(0.0), 30));

        assertTrue(md.contains("0.0%"), "测了 0% 就要如实显示 0%，这与「没测」是两回事");
        assertTrue(md.contains("未达标"), "测了没过必须判未达标");
    }

    @Test
    void collectedLowCoverageFailsThreshold() {
        String md = mockAiService.generateTestReport(requirement(), 3, new CoverageSummary(CoverageSample.of(72.0), CoverageSample.of(80.0), CoverageSample.of(90.0), 30));

        assertTrue(md.contains("72.0%"));
        assertTrue(md.contains("未达标"));
    }

    // ---------- 第二态：没测（未采集） ----------

    @Test
    void uncollectedCoverageNeverRendersZeroPercent() {
        String md = mockAiService.generateTestReport(requirement(), 3, new CoverageSummary(CoverageSample.notCollected(), CoverageSample.notCollected(), CoverageSample.notCollected(), 0));

        assertFalse(md.contains("0.0%"),
                "没采集到时不得出现 0.0%——那会被读成「实测 0%」");
        assertTrue(md.contains("未采集"), "必须明确写出「未采集」，让读者知道是没测而不是 0");
    }

    @Test
    void uncollectedCoverageIsNeitherPassNorFail() {
        String md = mockAiService.generateTestReport(requirement(), 3, new CoverageSummary(CoverageSample.notCollected(), CoverageSample.notCollected(), CoverageSample.notCollected(), 0));

        // 只看门禁表的「结论」列与最终结论段：说明文字里解释「既不判达标也不判未达标」是合法的，
        // 断言必须落在判定结果上，而不是整篇 contains（否则说明文字会把断言碰红，测出来的不是行为）。
        for (String row : gateRows(md)) {
            assertTrue(row.endsWith("未采集（未验证） |"),
                    "没测的门禁项结论列必须是「未采集（未验证）」，实际：" + row);
        }
        // 接口覆盖率本期未接入：它不是「没测」，所以结论列必须是「未接入」，不能被写成「未采集」——
        // 后者等于告诉用户「再传一份报告就有了」，而平台根本没有这条通道。
        String apiRow = apiCoverageRow(md);
        assertTrue(apiRow.contains(TestReportRenderer.NOT_INTEGRATED),
                "接口覆盖率行必须是「未接入（平台无采集通道）」，实际：" + apiRow);
        assertFalse(apiRow.contains("未采集"),
                "未接入 ≠ 未采集：前者等不到，后者等得到。实际：" + apiRow);
        String conclusion = sectionOf(md, "## 四、结论");
        assertFalse(conclusion.contains("全部质量门禁通过"),
                "「没测」不能判成「达标」——那是把不知道当成通过");
        assertFalse(conclusion.contains("存在未达标"),
                "「没测」也不能判成「测了没过」——那是另一种假结论");
        assertTrue(conclusion.contains("不能判定为通过"),
                "结论要明确：缺数据的报告不构成通过");
    }

    /**
     * 取出质量门禁表里<b>参与判定</b>的两行覆盖率（行 / 分支）。
     *
     * <p>v3.2 起不含接口覆盖率：它本期未接入，行内容固定是「未接入（平台无采集通道）」，
     * 拿它来做「未采集」判断只会得到恒假。要断言它请用 {@link #apiCoverageRow(String)}。</p>
     */
    private java.util.List<String> gateRows(String markdown) {
        java.util.List<String> rows = new java.util.ArrayList<>();
        for (String line : markdown.split("\\R")) {
            if (line.startsWith("| 单元测试")) {
                rows.add(line);
            }
        }
        return rows;
    }

    /** 接口覆盖率那行（本期未接入，不参与判定）。 */
    private String apiCoverageRow(String markdown) {
        for (String line : markdown.split("\\R")) {
            if (line.startsWith("| 接口测试覆盖率")) {
                return line;
            }
        }
        return "";
    }

    /** 取 markdown 中某个二级标题到下一个二级标题之间的内容。 */
    private String sectionOf(String markdown, String heading) {
        int start = markdown.indexOf(heading);
        if (start < 0) {
            return "";
        }
        int next = markdown.indexOf("\n## ", start + heading.length());
        return next < 0 ? markdown.substring(start) : markdown.substring(start, next);
    }

    // ---------- 第三态：部分采集（最容易搞混） ----------

    @Test
    void partiallyCollectedReportsEachLineHonestly() {
        // 行覆盖率采到了，分支/接口没采到
        String md = mockAiService.generateTestReport(requirement(), 3, new CoverageSummary(CoverageSample.of(93.0), CoverageSample.notCollected(), CoverageSample.notCollected(), 10));

        assertTrue(md.contains("93.0%"), "采到的那一项照常显示");
        assertTrue(md.contains("未采集"), "没采到的那两项必须标未采集，不能因为同表里有一项采到了就整体显示数字");
        assertFalse(md.contains("0.0%"), "未采集的两项不得落成 0.0%");
    }
}
