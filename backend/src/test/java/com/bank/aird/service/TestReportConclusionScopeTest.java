package com.bank.aird.service;

import com.bank.aird.service.CoverageSummary;
import com.bank.aird.entity.Requirement;
import com.bank.aird.service.codegen.TestReportComposer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ⑧ 报告结论的<b>判定范围</b>必须等于表内真判过的项（AC-38）。
 *
 * <h3>钉的是什么</h3>
 * <p>旧代码在 {@code TestReportComposer:114} 写死：「全部质量门禁通过，需求具备提测条件」——
 * 而同一张表里还有两行从来没判定过：</p>
 * <ul>
 *   <li><b>用例通过率</b>：全仓没有 {@code PASS_RATE} 阈值、没有回填通道，却被写成「未采集」
 *       （把「平台没这条通道」说成「这一次没采到」）；</li>
 *   <li><b>代码评审 Blocker/Critical</b>：硬写「0 | 0 | 达标」，等于宣称「查过了，一个都没有」，
 *       而平台根本不采集这个数。</li>
 * </ul>
 * <p>于是同一屏里：上表写着「未采集 / 未接入」，下面结论写着「全部通过」。**一个类自己跟自己
 * 矛盾，相隔不到二十行。** 用户只会读到结论。</p>
 *
 * <h3>为什么单列成判据</h3>
 * <p>这不是「文案不好听」。「全部……通过」是全称断言：它把没判过的项一起算进了通过。
 * 在这样的结论上签字的评审人，实际是被平台按着头签的。</p>
 */
class TestReportConclusionScopeTest {

    private final MockAiService mockAiService = new MockAiService();
    private final TestReportComposer composer = new TestReportComposer();

    private static Requirement requirement() {
        Requirement r = new Requirement();
        r.setTitle("个人理财产品线上申购");
        r.setCode("REQ-T1");
        return r;
    }

    /** Mock 链路（演示态默认走这条）。 */
    private String mockReport(CoverageSample line, CoverageSample branch, CoverageSample api) {
        return mockAiService.generateTestReport(requirement(), 3, new CoverageSummary(line, branch, api, 30));
    }

    /** 真实链路（⑧ 的 REAL 模式走这条）。 */
    private String realReport(CoverageSample line, CoverageSample branch, CoverageSample api) {
        return composer.render("个人理财产品线上申购", "REQ-T1", 3, new CoverageSummary(line, branch, api, 30));
    }

    private static String conclusionOf(String md) {
        int idx = md.indexOf("## 四、结论");
        assertTrue(idx >= 0, "报告里必须有一段「## 四、结论」，实际：\n" + md);
        return md.substring(idx);
    }

    // ---------- 1. 全称断言：三项达标也不许说「全部」 ----------

    @Test
    void 三项覆盖率达标时_结论不得做全称断言() {
        String md = realReport(CoverageSample.of(95.0), CoverageSample.of(100.0), CoverageSample.of(100.0));
        String conclusion = conclusionOf(md);

        assertFalse(conclusion.contains("全部质量门禁通过"),
                "表里还有两项未接入，说「全部通过」就是把没判过的项算进通过。实际：" + conclusion);
        assertTrue(conclusion.contains(TestReportRenderer.NOT_INTEGRATED),
                "结论还必须点名哪些项没判过——只说「不构成全量通过」而不说是哪些项，"
                        + "读者仍然不知道缺口在哪。实际：" + conclusion);
        assertTrue(conclusion.contains("不构成全量通过"),
                "必须明确交代这不是全量通过，否则读者仍会读成整体通过。实际：" + conclusion);
    }

    @Test
    void 结论必须点名它到底判了哪几项() {
        String conclusion = conclusionOf(realReport(
                CoverageSample.of(95.0), CoverageSample.of(100.0), CoverageSample.of(100.0)));

        assertTrue(conclusion.contains("单元测试行覆盖率"), "结论未点名判过的项：" + conclusion);
        assertTrue(conclusion.contains("单元测试分支覆盖率"), "结论未点名判过的项：" + conclusion);
        assertTrue(conclusion.contains("接口测试覆盖率"), "结论未点名判过的项：" + conclusion);
    }

    // ---------- 2. 术语：未接入 ≠ 未采集 ----------

    @Test
    void 用例通过率有通道但这次没拿到_写未采集并说明在等什么() {
        String md = realReport(CoverageSample.of(95.0), CoverageSample.of(100.0), CoverageSample.of(100.0));

        // 口径变更（v3.1 报告接收）：通过率此前确实是「未接入（平台无采集通道）」，
        // 因为平台没有任何接收测试报告的路径。现在 jacoco/surefire 上传通道已实现
        // （TestReportIngestService），继续写「未接入」就成了新的假话——
        // 通道存在、只是这次没传。AC-38 ① 要求两词字形可区分，正是为了这一刻能改对：
        // 「未采集」= 可等（传一份报告就行），「未接入」= 等不到（平台没有这条路）。
        assertTrue(md.contains("- 用例通过率：" + TestReportRenderer.PASS_RATE_NOT_COLLECTED),
                "没有收到 junit 报告时，通过率必须写「未采集」并说明在等哪份文件。实际：\n" + md);
        assertFalse(md.contains("- 用例通过率：" + TestReportRenderer.NOT_INTEGRATED),
                "通道已经实现了，再写「平台无采集通道」就是假话。实际：\n" + md);
        assertNotEquals(TestReportRenderer.PASS_RATE_NOT_COLLECTED, TestReportRenderer.NOT_INTEGRATED,
                "两个词必须字形可区分，否则读者分不出该等重传还是根本等不到");
    }

    @Test
    void 代码评审行不再宣称查过() {
        String md = realReport(CoverageSample.of(95.0), CoverageSample.of(100.0), CoverageSample.of(100.0));

        assertTrue(md.contains("| 代码评审 Blocker/Critical | = 0 | — | " + TestReportRenderer.NOT_INTEGRATED + " |"),
                "实测列不许写 0：平台根本不采集 Blocker/Critical 计数，写 0 是替没发生的检查做保证。实际：\n" + md);
        assertFalse(md.contains("| 代码评审 Blocker/Critical | 0 | 0 | 达标 |"),
                "旧的「0 | 0 | 达标」正是本次要消掉的假话");
    }

    // ---------- 3. 另两种组合：话不能串 ----------

    @Test
    void 有未采集时结论是有缺数据而不是通过也不是未达标() {
        String conclusion = conclusionOf(realReport(
                CoverageSample.of(95.0), CoverageSample.notCollected(), CoverageSample.of(100.0)));

        assertTrue(conclusion.contains("不能判定为通过"), "缺数据不能判通过。实际：" + conclusion);
        assertFalse(conclusion.contains("均达标"), "缺数据时不得出现「均达标」：" + conclusion);
        assertFalse(conclusion.contains("全部质量门禁通过"), "缺数据时更不许说全部通过：" + conclusion);
    }

    @Test
    void 有未达标时结论指向补齐而不是提测() {
        String conclusion = conclusionOf(realReport(
                CoverageSample.of(95.0), CoverageSample.of(60.0), CoverageSample.of(100.0)));

        assertTrue(conclusion.contains("未达标"), "必须点明未达标：" + conclusion);
        assertFalse(conclusion.contains("均达标"), "存在未达标时不得出现「均达标」：" + conclusion);
    }

    // ---------- 4. 两条链路必须逐字相同（AC-38 ④：不许再有双真值源） ----------

    @Test
    void Mock链路与真实链路产出逐字相同() {
        CoverageSample line = CoverageSample.of(93.5);
        CoverageSample branch = CoverageSample.of(100.0);
        CoverageSample api = CoverageSample.of(88.0);

        assertEquals(realReport(line, branch, api), mockReport(line, branch, api),
                "同一份输入，演示态与真实态必须给出同一份报告；"
                        + "两份正文各写一遍，正是 AC-38 那两条硬编码分叉出来的原因");
    }

    @Test
    void 未采集场景下两条链路同样逐字相同() {
        CoverageSample line = CoverageSample.notCollected();
        CoverageSample branch = CoverageSample.notCollected();
        CoverageSample api = CoverageSample.notCollected();

        assertEquals(realReport(line, branch, api), mockReport(line, branch, api),
                "未采集分支也要同源——上一版正是这条分支在两处各写了一句文案");
    }
}
