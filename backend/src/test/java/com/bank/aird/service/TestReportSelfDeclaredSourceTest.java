package com.bank.aird.service;

import com.bank.aird.entity.Requirement;
import com.bank.aird.service.codegen.TestReportComposer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「自证」这份来源必须出现在 ⑧ 报告里，且只在它成立时出现。
 *
 * <h3>为什么需要这组判据</h3>
 * <p>{@code ownership=VERIFIED} 有两种来路：①与平台记录的提交<b>比对通过</b>；②平台<b>没有</b>记录，
 * 被验 commit 取自上传人声明，比对两边同源、结果恒真。后者的数字是真的，但<b>没有外部锚点</b>。
 * 在这组判据之前，这个来源只活在 ⑥⑦ 面板的接收流水卡片上；而实际做放行判断的人看的是 ⑧ 报告——
 * 他读到的是「三项均达标、已采集」，看不到「这三项没有外部锚点」。</p>
 *
 * <p>判据分两半，缺一半就白做：</p>
 * <ul>
 *   <li><b>该说的时候说</b>：{@code selfDeclared=true} → 含「读数来源：外部报告（自证）」且含「不证明」，
 *       并且必须出现在门禁表<b>之前</b>（先知道来源，再看数字；写在表后等于让人先读结论）。</li>
 *   <li><b>不该说的时候一个字都不说</b>：{@code selfDeclared=false} → 全文不含「自证」。
 *       这条专防「无条件输出」的假绿：只测「true 时包含」的话，把判断改成恒真也能过。</li>
 * </ul>
 *
 * <p>还有一条边界：<b>结论段不因自证而降级</b>。降级成「不能判定」会让「客户 CICD、平台无 codegen
 * 记录」的场景全卡死，那是产品口径；这一笔只补来源标签。</p>
 */
class TestReportSelfDeclaredSourceTest {

    private final MockAiService mockAiService = new MockAiService();
    private final TestReportComposer composer = new TestReportComposer();

    private static Requirement requirement() {
        Requirement r = new Requirement();
        r.setTitle("个人理财产品线上申购");
        r.setCode("REQ-T1");
        return r;
    }

    /** 三项达标、有用例统计的汇总；只由 {@code selfDeclared} 区分来源。 */
    private static CoverageSummary summary(boolean selfDeclared) {
        return new CoverageSummary(CoverageSample.of(95.0), CoverageSample.of(100.0),
                CoverageSample.of(100.0), 30, CoverageSample.of(100.0), 0, selfDeclared);
    }

    private String realReport(boolean selfDeclared) {
        return composer.render("个人理财产品线上申购", "REQ-T1", 3, summary(selfDeclared));
    }

    private String mockReport(boolean selfDeclared) {
        return mockAiService.generateTestReport(requirement(), 3, summary(selfDeclared));
    }

    @Test
    void 自证报告必须标出来源且说明它不证明什么() {
        String md = realReport(true);

        assertTrue(md.contains(TestReportRenderer.SELF_DECLARED_NOTICE),
                "自证报告没有标来源，看报告的人只会读到「三项均达标」：\n" + md);
        assertTrue(md.contains("读数来源：外部报告（自证）"), md);
        assertTrue(md.contains("不证明"), "必须说清它不证明什么，否则「自证」只是个没用的标签：\n" + md);
        assertTrue(md.contains("待验代码"), "要把「不证明该提交就是待验代码」这句话说出来：\n" + md);
    }

    @Test
    void 来源标签必须出现在门禁表之前() {
        String md = realReport(true);

        int notice = md.indexOf(TestReportRenderer.SELF_DECLARED_NOTICE);
        int table = md.indexOf("## 二、质量门禁结果");
        assertTrue(notice >= 0 && table >= 0, "找不到来源段或门禁表：\n" + md);
        assertTrue(notice < table,
                "来源标签写在门禁表之后，等于让人先看完「达标」再看「没有外部锚点」：\n" + md);
    }

    /** Mock 链路（演示态默认走这条）与真实链路共用同一份渲染，来源标签两侧都得在。 */
    @Test
    void Mock链路同样标出来源() {
        assertTrue(mockReport(true).contains(TestReportRenderer.SELF_DECLARED_NOTICE),
                "Mock 链路漏标来源：同一个需求的两份报告给出两个说法，正是这个类要消灭的那种事");
    }

    /**
     * 非自证时全文不得出现「自证」二字。
     *
     * <p>不仅是「不加一句『来源：平台比对通过』」——那句会把「没有自证」说成「验证过」；
     * 也要求别处不许漏出这个词。这条是「恒真输出」变异唯一能被抓住的地方。</p>
     */
    @Test
    void 非自证报告不得出现自证字样() {
        String real = realReport(false);
        String mock = mockReport(false);

        assertFalse(real.contains("自证"), "平台比对通过时还写「自证」，等于把有锚点的证据说成没锚点：\n" + real);
        assertFalse(mock.contains("自证"), mock);
        assertFalse(real.contains("读数来源"), "没来源问题就不要开「读数来源」这一节，避免读者以为在暗示什么：" + real);
    }

    /** 结论段不因自证而降级：拦不拦是产品口径，这一笔只补来源。 */
    @Test
    void 自证不改变结论口径() {
        String md = realReport(true);
        String conclusion = md.substring(md.indexOf("## 四、结论"));

        assertFalse(conclusion.contains("自证"), "来源标签只摆在门禁表前，结论段不掺来源判断：" + conclusion);
        assertFalse(conclusion.contains("不能判定"),
                "自证不等于不能判定——降级会让无 codegen 记录的客户 CICD 场景全卡死，那是产品要拍板的事：" + conclusion);
        assertTrue(conclusion.contains("均达标"), "达标事实照写，只是多了来源标签：" + conclusion);
    }
}
