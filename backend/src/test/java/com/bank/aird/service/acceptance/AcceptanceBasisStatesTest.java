package com.bank.aird.service.acceptance;

import com.bank.aird.enums.BasisKind;
import com.bank.aird.enums.BasisState;
import com.bank.aird.support.TextInvariants;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * 依据行四态的判定内核 + 文案契约（设计 §9 T-A 的 A5~A6，外加四句文案的自检）。
 *
 * <p><b>四态与六态正交</b>：依据失效（{@code FACT_VANISHED}）不等于验收失效——
 * 挂着的那条记录被清掉之后，AC 仍然是「已验收·有依据」，只是依据行显示"查不到了"。</p>
 */
class AcceptanceBasisStatesTest {

    @Test
    @DisplayName("A5 人工声明 → MANUAL_STATEMENT；系统依据三档各一条")
    void classifiesFourBasisStates() {
        assertEquals(BasisState.MANUAL_STATEMENT, BasisStates.classify(BasisKind.MANUAL, false, false));
        // 人工声明的态不因「事实是否存在」改变：MANUAL 根本没有事实可查
        assertEquals(BasisState.MANUAL_STATEMENT, BasisStates.classify(BasisKind.MANUAL, true, true));

        assertEquals(BasisState.FACT_MATCHED, BasisStates.classify(BasisKind.REPORT_INGEST, true, true));
        assertEquals(BasisState.FACT_CHANGED, BasisStates.classify(BasisKind.REPORT_INGEST, true, false));
        assertEquals(BasisState.FACT_VANISHED, BasisStates.classify(BasisKind.REPORT_INGEST, false, false));
        // 记录不存在时，「结论是否相等」这个入参没有意义，不得让结论翻转
        assertEquals(BasisState.FACT_VANISHED, BasisStates.classify(BasisKind.REPORT_INGEST, false, true));

        assertEquals(BasisState.FACT_MATCHED, BasisStates.classify(BasisKind.COMMIT_VERIFY, true, true));
    }

    @Test
    @DisplayName("A6 系统依据的记录不存在 → FACT_VANISHED，不得误报成 FACT_CHANGED")
    void vanishedIsNotChanged() {
        BasisState state = BasisStates.classify(BasisKind.COMMIT_VERIFY, false, false);
        assertEquals(BasisState.FACT_VANISHED, state);
        assertNotEquals(BasisState.FACT_CHANGED, state,
                "「记录查不到」与「记录还在但结论变了」是两种事实：前者是数据被清，"
                        + "后者是记录被改写。混在一起会让用户以为有人动过报告");
    }

    @Test
    @DisplayName("四态文案：可读、两两不相等、且不含「通过/达标/已验证/已核验」")
    void statementsAreReadableDistinctAndClaimFree() {
        Set<String> statements = new HashSet<>();
        Set<String> labels = new HashSet<>();
        for (BasisState state : BasisState.values()) {
            TextInvariants.assertReadable(state.getLabel(), "BasisState." + state.name() + ".label");
            TextInvariants.assertReadable(state.getStatement(), "BasisState." + state.name() + ".statement");
            statements.add(state.getStatement());
            labels.add(state.getLabel());
            // 「平台可回查」说的是"记录当时存在且属于本需求"，不是"结论达标"，与「已核验」也不是同一个词，
            // 所以下面这四个词对四态文案都应当是可断言的红线（FACT_MATCHED 也含在内）。
            for (String forbidden : Arrays.asList("通过", "达标", "已验证", "已核验")) {
                org.junit.jupiter.api.Assertions.assertFalse(
                        state.getStatement().contains(forbidden),
                        state.name() + " 的文案含「" + forbidden + "」：本平台不判断依据是否为真（设计 §8.1）。实际："
                                + state.getStatement());
            }
        }
        assertEquals(BasisState.values().length, statements.size(), "四句 statement 必须两两不相等（防复制粘贴忘改）");
        assertEquals(BasisState.values().length, labels.size(), "四个 label 必须两两不相等");
    }

    /**
     * label 与 statement 必须用同一套动词。
     *
     * <p><b>这条守的是一个真实发生过的漏法</b>：{@code FACT_MATCHED} 的 label 改成了「平台可回查」，
     * 而 statement 还留着「平台已核实」——列表说"可回查"、点开说"已核实"，用户会以为点开之后
     * 平台额外做了什么。只断言 label 或只断言 statement，都拦不住这种"改一半"。</p>
     *
     * <p>判据写成"禁用词"而不是"允许词"：{@code 已核实} 这个措辞一律不许出现（平台只能回查，
     * 不能核实结论），四态里任何一处漏改都会红。</p>
     */
    @Test
    @DisplayName("label 与 statement 动词一致：「已核实」这个词在四态里一律不许出现")
    void labelAndStatementShareTheSameVerb() {
        for (BasisState state : BasisState.values()) {
            org.junit.jupiter.api.Assertions.assertFalse(state.getLabel().contains("已核实"),
                    state.name() + " 的 label 含「已核实」：平台只能回查记录，不能核实结论。实际：" + state.getLabel());
            org.junit.jupiter.api.Assertions.assertFalse(state.getStatement().contains("已核实"),
                    state.name() + " 的 statement 含「已核实」。典型漏法就是只改了 label 没改 statement——"
                            + "列表说「可回查」、展开说「已核实」，用户会以为点开之后做了什么。实际："
                            + state.getStatement());
        }
        // 正向控制：确实有一个态在说"可回查"，否则上面两条"不含"就是空跑
        org.junit.jupiter.api.Assertions.assertTrue(BasisState.FACT_MATCHED.getStatement().contains("可回查"),
                "FACT_MATCHED 的 statement 必须说「可回查」（动词与 label 一致）。实际："
                        + BasisState.FACT_MATCHED.getStatement());
    }
}
