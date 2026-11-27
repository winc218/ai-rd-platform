package com.bank.aird.service.acceptance;

import com.bank.aird.enums.AcAcceptanceState;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.enums.AcceptGateState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AC 六态 + 护栏态的判定内核（设计 §9 T-A 的 A1~A4）。
 *
 * <p><b>为什么是纯单测</b>：E（核验未启用期间完成）、F（机制启用前完成）、INCONSISTENT 三种态
 * 都是"某个历史时刻留下的数据形状"。靠容器造它们要连带造需求/故事/AC/依据，
 * 造不出来的判据等于没有判据——所以判定内核零 Spring 依赖，直接喂标量。</p>
 *
 * <p><b>A4 是本轮最重要的一条</b>：它钉住"E/F 不满足门禁"，也就是 lead 推翻 PRD §4.0
 * 「E → 是（豁免）」的那一行。若有人把 E/F 改成 true，改成"看起来合理"的豁免，
 * 门禁在开启当天就等于不存在（历史全通过）。</p>
 */
class AcceptanceStatesTest {

    private static final Instant NOW = Instant.parse("2026-11-27T10:00:00Z");

    private static AcceptGateState gate(String raw) {
        return "-".equals(raw) ? null : AcceptGateState.valueOf(raw);
    }

    /**
     * A1：七态各一条，少一行就是少一态。
     *
     * <p>列序：澄清状态 / 是否已验收 / 验收轮次 / 当前轮有效依据数 / 是否有免证 / gate_at_accept / 期望态。
     * 轮次为 {@code -} 表示 null（机制启用前的验收既没有轮次也没有开关标记）。</p>
     */
    @ParameterizedTest(name = "[{index}] {0} accepted={1} round={2} basis={3} exempt={4} gate={5} → {6}")
    @CsvSource({
            // 未验收：只看澄清态
            "NOT_CLARIFIED,   false, -, 0, false, -,      A_NOT_CLARIFIED",
            "CLARIFIED,       false, -, 0, false, -,      B_CLARIFIED_NOT_ACCEPTED",
            // 已验收 + 有依据（开关标记无关：写路径只会在 GATE_ON 下产出依据）
            "CLARIFIED,       true,  1, 2, false, GATE_ON, C_ACCEPTED_WITH_BASIS",
            // 已验收 + 免证
            "CLARIFIED,       true,  1, 0, true,  GATE_ON, D_ACCEPTED_EXEMPT",
            // 已验收 + 关闭期间完成
            "CLARIFIED,       true,  1, 0, false, GATE_OFF, E_ACCEPTED_GATE_OFF",
            // 已验收 + 机制启用前完成（当时连轮次都没有）
            "CLARIFIED,       true,  -, 0, false, -,       F_ACCEPTED_BEFORE_MECHANISM",
            // 护栏态：GATE_ON 却既无依据也无免证
            "CLARIFIED,       true,  1, 0, false, GATE_ON, INCONSISTENT"
    })
    @DisplayName("A1 七态逐条判定（含两个护栏态）")
    void classifiesAllSevenStates(String status, boolean accepted, String roundRaw, int basisCount,
                                  boolean exempt, String gateRaw, String expected) {
        AcAcceptanceState actual = AcAcceptanceStates.classify(
                AcStatus.valueOf(status),
                accepted ? NOW : null,
                "-".equals(roundRaw) ? null : Integer.valueOf(roundRaw),
                basisCount,
                exempt ? NOW : null,
                gate(gateRaw));
        assertEquals(AcAcceptanceState.valueOf(expected), actual);
    }

    @Test
    @DisplayName("A1b 穷举 (开关标记 × 轮次) 四种组合：不存在第五种未定义组合")
    void allGateAndRoundCombinationsAreClassified() {
        // ① (无标记, 无轮次) → F：机制启用前的验收，两个列都还没有
        assertEquals(AcAcceptanceState.F_ACCEPTED_BEFORE_MECHANISM, classify(null, 0, null, null));

        // ② (无标记, 有轮次) → INCONSISTENT：写路径不可达
        assertEquals(AcAcceptanceState.INCONSISTENT, classify(1, 0, null, null),
                "有轮次却没有开关标记：两列同一版引入，只可能是绕过写路径改库");

        // ③ (有标记, 无轮次) → INCONSISTENT：写路径不可达（与有没有依据无关）
        assertEquals(AcAcceptanceState.INCONSISTENT, classify(null, 2, null, AcceptGateState.GATE_ON));
        assertEquals(AcAcceptanceState.INCONSISTENT, classify(null, 0, null, AcceptGateState.GATE_OFF));

        // ④ (有标记, 有轮次) → 按标记值分 C/D/E
        assertEquals(AcAcceptanceState.C_ACCEPTED_WITH_BASIS, classify(1, 1, null, AcceptGateState.GATE_ON));
        assertEquals(AcAcceptanceState.D_ACCEPTED_EXEMPT, classify(1, 0, NOW, AcceptGateState.GATE_ON));
        assertEquals(AcAcceptanceState.E_ACCEPTED_GATE_OFF, classify(1, 0, null, AcceptGateState.GATE_OFF));
        assertEquals(AcAcceptanceState.INCONSISTENT, classify(1, 0, null, AcceptGateState.GATE_ON),
                "GATE_ON 却既无依据也无免证 → 护栏态");
    }

    @Test
    @DisplayName("A1c 判定顺序：GATE_OFF 的验收即使有有效依据也仍是 E（补挂不能洗白历史验收）")
    void gateOffStaysEWithBasis() {
        AcAcceptanceState state = classify(1, 3, null, AcceptGateState.GATE_OFF);
        assertEquals(AcAcceptanceState.E_ACCEPTED_GATE_OFF, state,
                "先看依据、后看开关的顺序会留后门：关闭期验收的 AC 只要事后补挂一条依据，"
                        + "就会先命中 C 变成达标——一次补挂把历史验收洗白");
        assertFalse(AcAcceptanceStates.gateSatisfied(state), "E 永不满足门禁");
        assertNotEquals(AcAcceptanceState.C_ACCEPTED_WITH_BASIS, state);
    }

    /** 便捷入口：本轮次/依据数/开关组合。 */
    private static AcAcceptanceState classify(Integer round, int basisCount, java.time.Instant exemptAt,
                                              AcceptGateState gate) {
        return AcAcceptanceStates.classify(AcStatus.CLARIFIED, NOW, round, basisCount, exemptAt, gate);
    }

    @Test
    @DisplayName("A2 GATE_ON 却无依据无免证 → INCONSISTENT，且不得落进 C/D/E/F 任何一态")
    void gateOnWithoutBasisOrExemptIsInconsistent() {
        AcAcceptanceState state = AcAcceptanceStates.classify(
                AcStatus.CLARIFIED, NOW, 3, 0, null, AcceptGateState.GATE_ON);

        assertEquals(AcAcceptanceState.INCONSISTENT, state);
        // 逐态排除：静默归入任何一个"看起来合格/可解释"的态都是缺陷
        assertNotEquals(AcAcceptanceState.C_ACCEPTED_WITH_BASIS, state);
        assertNotEquals(AcAcceptanceState.D_ACCEPTED_EXEMPT, state);
        assertNotEquals(AcAcceptanceState.E_ACCEPTED_GATE_OFF, state);
        assertNotEquals(AcAcceptanceState.F_ACCEPTED_BEFORE_MECHANISM, state);
        assertFalse(AcAcceptanceStates.gateSatisfied(state), "护栏态绝不满足门禁");
    }

    @Test
    @DisplayName("A3 gate_at_accept=null 且无轮次 → F，且必须与 E 区分（PRD A5：不得无标记推断开关状态）")
    void nullGateMarkIsFNotE() {
        // 机制启用前的验收：连轮次都没有（accept_round 是 V45 才有的列）
        AcAcceptanceState state = AcAcceptanceStates.classify(
                AcStatus.CLARIFIED, NOW, null, 0, null, null);

        assertEquals(AcAcceptanceState.F_ACCEPTED_BEFORE_MECHANISM, state);
        assertNotEquals(AcAcceptanceState.E_ACCEPTED_GATE_OFF, state,
                "null 是「当时开关状态没有标记」，不是「当时是关的」——"
                        + "把 null 并进 E 等于在没有标记的情况下推断历史配置（PRD A5 禁止）");
        // 两态都不满足门禁：区分它们是为了文案准确，不是为了放松判定
        assertFalse(AcAcceptanceStates.gateSatisfied(state));
    }

    @Test
    @DisplayName("A4 gateSatisfied 只对 C/D 为 true：E、F 必须为 false（推翻 PRD「E 豁免」的那一行）")
    void gateSatisfiedOnlyForCAndD() {
        int satisfied = 0;
        for (AcAcceptanceState state : AcAcceptanceState.values()) {
            boolean expected = state == AcAcceptanceState.C_ACCEPTED_WITH_BASIS
                    || state == AcAcceptanceState.D_ACCEPTED_EXEMPT;
            assertEquals(expected, AcAcceptanceStates.gateSatisfied(state),
                    state.name() + " 的 gateSatisfied 判定错误："
                            + "E/F 若为 true，门禁开启当天全部历史验收自动通过 = 门禁无效");
            if (expected) {
                satisfied++;
            }
        }
        assertEquals(2, satisfied, "满足门禁的态必须恰好两个（C、D）；多一个就是放宽了口径");
        assertFalse(AcAcceptanceStates.gateSatisfied(AcAcceptanceState.E_ACCEPTED_GATE_OFF),
                "E（核验未启用期间完成）必须重新验收");
        assertFalse(AcAcceptanceStates.gateSatisfied(AcAcceptanceState.F_ACCEPTED_BEFORE_MECHANISM),
                "F（机制启用前完成）必须重新验收");
    }
}
