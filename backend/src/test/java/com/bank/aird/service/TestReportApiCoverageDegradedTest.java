package com.bank.aird.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 接口覆盖率「未接入」而非「未采集」（v3.2 ⑦ 门禁降级）。
 *
 * <h3>为什么要单列一组判据</h3>
 * <p>接口覆盖率需要「用例 ↔ 接口清单」映射：jacoco 给行/分支、surefire 给用例结果，
 * 两者都不含「哪些接口被测过」，所以平台<b>根本没有</b>这条采集通道。旧实现把它当
 * 「未采集（尚未收到 surefire/junit 报告）」渲染，并算进「有门禁项未采集 → 不能判定」——
 * 后果有两层：</p>
 * <ol>
 *   <li><b>说错了话</b>：读者以为再传一份报告就能补上，而事实是等不到（{@code 26-证据分级}
 *       把「未采集 / 未接入」分字形，正是为这一刻能改对）；</li>
 *   <li><b>判死了 ⑦</b>：读数恒为未采集 → 门禁恒 {@code NOT_VERIFIED}，⑦ 永远过不去。</li>
 * </ol>
 * <p>客户 2026-11-15 拍板「本期不做，⑦ 门禁降级」：⑦ 只看「接口用例无阻断失败」。</p>
 */
class TestReportApiCoverageDegradedTest {

    private static String render(CoverageSummary cov) {
        return TestReportRenderer.render("个人理财产品线上申购", "REQ-T1", 3, cov);
    }

    /** 行/分支达标，接口覆盖率「没采到」（这正是现网 ⑦ 的真实状态）。 */
    private static CoverageSummary lineAndBranchCollected() {
        return new CoverageSummary(CoverageSample.of(95.0), CoverageSample.of(100.0),
                CoverageSample.notCollected(), 30);
    }

    @Test
    void 接口覆盖率行写成未接入而不是未采集() {
        String md = render(lineAndBranchCollected());

        assertTrue(md.contains(TestReportRenderer.API_COVERAGE_ROW),
                "接口覆盖率行必须是「未接入（平台无采集通道）」：\n" + md);
        assertFalse(md.contains("接口测试覆盖率 | = 100% |"),
                "不参与判定的项不许摆阈值，否则读者以为它被判过：\n" + md);
    }

    /**
     * 接口覆盖率未采集<b>不该</b>触发「有门禁项未采集」那段说明。
     *
     * <p>判据落在整段说明文字上（而不是「未采集」三个字）：用例通过率行合法地含有「未采集」
     * （那是有通道、这次没拿到），拿它当判据会误伤。</p>
     */
    @Test
    void 接口覆盖率未采集不触发缺数据说明() {
        String md = render(lineAndBranchCollected());

        assertFalse(md.contains("本次有门禁项**未采集到执行结果**"),
                "接口覆盖率没有通道，不该被算成「这次没拿到」：\n" + md);
        assertFalse(md.contains("不能判定为通过"),
                "行/分支都达标时结论不该被一个未接入的项拖成「不能判定」：\n" + md);
    }

    @Test
    void 结论写明接口覆盖率未接入且不参与判定() {
        String conclusion = render(lineAndBranchCollected());
        int idx = conclusion.indexOf("## 四、结论");
        assertTrue(idx >= 0, "报告缺少结论段：\n" + conclusion);
        conclusion = conclusion.substring(idx);

        assertTrue(conclusion.contains("接口测试覆盖率") && conclusion.contains("未接入"),
                "结论必须点名这一项是「未接入」：" + conclusion);
        assertTrue(conclusion.contains("不参与判定"),
                "光说未接入还不够，要说清它不参与判定：" + conclusion);
        assertFalse(conclusion.contains("三项均达标"),
                "接口覆盖率不在判定范围内，写「三项均达标」就是替没判过的项做保证：" + conclusion);
        assertFalse(conclusion.contains("全部质量门禁通过"),
                "表里还有两项从未判定，不许说全部通过：" + conclusion);
    }

    /** 行覆盖率真的没采到时，那段「缺数据」说明必须照旧出现——降级不能顺手把这半边也关掉。 */
    @Test
    void 行覆盖率未采集仍然触发缺数据说明并判不能通过() {
        String md = render(new CoverageSummary(CoverageSample.notCollected(), CoverageSample.of(100.0),
                CoverageSample.notCollected(), 0));

        assertTrue(md.contains("本次有门禁项**未采集到执行结果**"),
                "行覆盖率是有通道的，没采到就该说清在等哪份报告：\n" + md);
        assertTrue(md.substring(md.indexOf("## 四、结论")).contains("不能判定为通过"),
                "缺数据不能判通过：\n" + md);
    }

    /**
     * ⑦ 报告缺失 → 结论必须说「未收到」，且与「未接入」用词可区分。
     *
     * <p>覆盖率是<b>没有通道</b>（未接入），报告是<b>这次没交</b>（未收到）。混用会让读者以为
     * ⑦ 的问题也出在平台侧，于是永远不去补那份报告。</p>
     */
    @Test
    void 没有七阶段报告时结论要说未收到() {
        // 4 参构造 → apiReportVerified=false（保守：没写明就是没有）
        String md = render(lineAndBranchCollected());
        String conclusion = md.substring(md.indexOf("## 四、结论"));

        assertTrue(conclusion.contains("未收到"), "没收到 ⑦ 报告必须说出口：" + conclusion);
        assertTrue(conclusion.contains("该项未判定"), "要说清后果，否则读者以为它已判过：" + conclusion);
        assertFalse(conclusion.contains("三项均达标"), conclusion);
    }

    /** 收到 ⑦ 报告时，一个字都不许提「未收到」——否则成了反向假话。 */
    @Test
    void 有七阶段报告时结论不提未收到() {
        String md = TestReportRenderer.render("个人理财产品线上申购", "REQ-T1", 3,
                new CoverageSummary(CoverageSample.of(95.0), CoverageSample.of(100.0),
                        CoverageSample.notCollected(), 30,
                        CoverageSample.of(100.0), 0, false, true));
        String conclusion = md.substring(md.indexOf("## 四、结论"));

        assertFalse(conclusion.contains("未收到"),
                "报告已经收到了，还说「未收到」就是新的假话：" + conclusion);
        assertTrue(conclusion.contains("未接入"),
                "接口覆盖率的「未接入」口径仍要在：" + conclusion);
    }

    /** 判定范围也要跟着少一项：只判行/分支（有用例统计时再加通过率）。 */
    @Test
    void 结论只点数已判定的两项() {
        String conclusion = render(lineAndBranchCollected());
        conclusion = conclusion.substring(conclusion.indexOf("## 四、结论"));

        assertTrue(conclusion.contains("已判定的两项"), "现在只判行覆盖率与分支覆盖率：" + conclusion);
        assertTrue(conclusion.contains("单元测试行覆盖率") && conclusion.contains("单元测试分支覆盖率"),
                "要逐项点名，别只说「两项」：" + conclusion);
        assertFalse(conclusion.contains("三项"),
                "没采到通过率时只能是两项，出现「三项」说明把接口覆盖率又算回判定范围了：" + conclusion);
    }
}
