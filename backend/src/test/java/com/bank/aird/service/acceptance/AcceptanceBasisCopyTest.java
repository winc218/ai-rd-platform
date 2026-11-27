package com.bank.aird.service.acceptance;

import com.bank.aird.enums.AcAcceptanceState;
import com.bank.aird.enums.BasisState;
import com.bank.aird.support.TextInvariants;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 状态文案的<b>内容级</b>判据（设计 §9 T-E 的 E9~E11）。
 *
 * <h3>为什么"文案"值得单独一个测试类</h3>
 * <p>本版所有用户可见的状态字样只有两个真值来源：{@link AcAcceptanceState}（七态）与
 * {@link BasisState}（四依据态）。前端零字面量、只渲染服务端下发的 {@code label} /
 * {@code statement}。这意味着<b>这 11 条文案就是界面上会出现的全部措辞</b>——
 * 它们写错，界面上没有任何一层能兜住。</p>
 *
 * <h3>三条断言各拦一种错</h3>
 * <ol>
 *   <li><b>E9 可读性</b>：{@link TextInvariants#assertReadable} 只判字符集，不看语义。
 *       它拦的是"整份文件被另存为 GBK 后按 UTF-8 编译"这类事故——那种情况下生产代码与测试里的
 *       同一句话会<b>一起</b>变成乱码，{@code equals} 照样绿，用户看到的是「锟斤拷」。</li>
 *   <li><b>E10 两两不同</b>：拦"复制粘贴忘改"。两条不同的状态共用一句话时，用户点开两条
 *       会看到同样的解释，而系统其实认为它们不一样——这种错看起来像"平台在敷衍"。</li>
 *   <li><b>E11 禁用词</b>：拦"把「记录还在」说成「结论达标」"。平台对依据能做的只有
 *       "这条记录当时存在、内容没被事后改动"，说「通过 / 达标 / 已验证 / 已核验」是把
 *       一个<b>事实核对</b>说成了<b>结论背书</b>（设计 §8.1 / PRD §5.1 对外措辞）。</li>
 * </ol>
 *
 * <p><b>E11 的三条自检（否则它可能只是"碰巧没出现"）</b>：禁用词表非空、扫描器对每个词都
 * 真能命中、允许的措辞（"平台可回查"）不被误伤。缺了自检，"列表里一个词都没有"这件事
 * 既可能因为文案干净，也可能因为扫描逻辑写错了。</p>
 */
class AcceptanceBasisCopyTest {

    /**
     * 禁用词（PRD §5.1）：「通过」「达标」「已验证」「已核验」。
     *
     * <p>{@code FACT_MATCHED} 的措辞「平台可回查」<b>不</b>在禁用之列，差别是实质性的：
     * 它说的是「这条记录当时存在且属于本需求」，不是「这条验收条件已通过」。
     * 所以本类的白名单为空、禁用词表只有这四个，允许的措辞靠"不在表里"自然通过。</p>
     */
    private static final List<String> FORBIDDEN = List.of("通过", "达标", "已验证", "已核验");

    /** 七态 + 四依据态的全部文案（label 与 statement 都是用户可见文本）。 */
    private static List<Copy> allCopy() {
        List<Copy> copies = new ArrayList<>();
        for (AcAcceptanceState state : AcAcceptanceState.values()) {
            copies.add(new Copy("AcAcceptanceState." + state.name() + ".label", state.getLabel()));
            copies.add(new Copy("AcAcceptanceState." + state.name() + ".statement", state.getStatement()));
        }
        for (BasisState state : BasisState.values()) {
            copies.add(new Copy("BasisState." + state.name() + ".label", state.getLabel()));
            copies.add(new Copy("BasisState." + state.name() + ".statement", state.getStatement()));
        }
        return copies;
    }

    // ---------------------------------------------------------------- E9

    @Test
    @DisplayName("E9 可读性：七态 + 四依据态的 label / statement 全部通过 TextInvariants.assertReadable")
    void everyCopyIsReadable() {
        List<Copy> copies = allCopy();
        assertEquals((AcAcceptanceState.values().length + BasisState.values().length) * 2, copies.size(),
                "文案条数必须是 (7 + 4) × 2 = 22 条：少一条说明某个枚举没进断言");
        for (Copy copy : copies) {
            TextInvariants.assertReadable(copy.text(), copy.what());
        }
    }

    // ---------------------------------------------------------------- E10

    @Test
    @DisplayName("E10 两两不同：11 条 statement 互不相等、11 条 label 互不相等")
    void statementsAndLabelsArePairwiseDistinct() {
        assertPairwiseDistinct(allCopy().stream()
                .filter(copy -> copy.what().endsWith(".statement")).toList(), "statement");
        assertPairwiseDistinct(allCopy().stream()
                .filter(copy -> copy.what().endsWith(".label")).toList(), "label");
    }

    private static void assertPairwiseDistinct(List<Copy> copies, String kind) {
        assertEquals(AcAcceptanceState.values().length + BasisState.values().length, copies.size(),
                kind + " 应有 11 条");
        for (int i = 0; i < copies.size(); i++) {
            for (int j = i + 1; j < copies.size(); j++) {
                assertFalse(copies.get(i).text().equals(copies.get(j).text()),
                        "两条 " + kind + " 一字不差（复制粘贴忘改）：" + copies.get(i).what()
                                + " 与 " + copies.get(j).what() + " 都是「" + copies.get(i).text() + "」");
            }
        }
    }

    // ---------------------------------------------------------------- E11

    @Test
    @DisplayName("E11 禁用词：22 条文案内不含「通过 / 达标 / 已验证 / 已核验」")
    void noCopyClaimsTheBasisIsVerified() {
        // ---- 自检 1：禁用词表本身非空（空列表会让下面的断言恒真） ----
        assertEquals(4, FORBIDDEN.size(), "禁用词表不能为空或被改短");

        // ---- 自检 2：扫描器对每个词都真能命中（否则"一个都没扫到"没有信息量） ----
        for (String word : FORBIDDEN) {
            assertTrue(contains("该验收条件已" + word + "，可以交付", word),
                    "禁用词扫描器扫不到「" + word + "」——那本方法的绿就没有意义了");
        }
        // ---- 自检 3：允许的措辞不被误伤 ----
        assertFalse(contains(BasisState.FACT_MATCHED.getStatement(), "已核验"),
                "「平台可回查」不是「已核验」，不该被误判：" + BasisState.FACT_MATCHED.getStatement());

        List<String> hits = new ArrayList<>();
        for (Copy copy : allCopy()) {
            for (String word : FORBIDDEN) {
                if (contains(copy.text(), word)) {
                    hits.add(copy.what() + " 含「" + word + "」");
                }
            }
        }
        assertTrue(hits.isEmpty(),
                "★ 状态文案不得声称依据「" + String.join("/", FORBIDDEN) + "」——平台只能保证"
                        + "「这条记录当时存在、内容没被事后改动」，保证不了结论对不对（设计 §8.1）：" + hits);
    }

    @Test
    @DisplayName("E11b 措辞分工：人工声明说「平台未核实」，系统依据说「平台可回查」（不能都说成核实过）")
    void manualAndFactualCopyAreDistinguishable() {
        String manual = BasisState.MANUAL_STATEMENT.getStatement();
        String factual = BasisState.FACT_MATCHED.getStatement();

        assertTrue(manual.contains("未核实"), "人工声明必须明确说「平台未核实」：" + manual);
        assertTrue(factual.contains("可回查"), "系统依据只能承诺「可回查」（不是「已核实」）：" + factual);
        assertFalse(factual.contains("未核实"), "两条整句会在同一屏并排出现，不能都提「未核实」：" + factual);
        assertFalse(manual.contains("可回查"), "人工声明没有记录可回查：" + manual);
        // 用词方向必须相反：一句"没核实"、一句"能回查"，用户才分得清哪句是平台说的
        assertTrue(manual.contains("人工") && factual.contains("记录"),
                "人工声明要落在「人工」，系统依据要落在「记录」：" + manual + " / " + factual);
    }

    /**
     * 词表命中判定（忽略大小写，中文无影响；保留以便将来加英文禁用词）。
     *
     * @param text 待扫文案
     * @param word 禁用词
     * @return true = 命中
     */
    private static boolean contains(String text, String word) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(word.toLowerCase(Locale.ROOT));
    }

    /** 一条待判文案 + 它的位置（失败信息里要能指到是哪个枚举的哪个字段）。 */
    private record Copy(String what, String text) {
    }
}
