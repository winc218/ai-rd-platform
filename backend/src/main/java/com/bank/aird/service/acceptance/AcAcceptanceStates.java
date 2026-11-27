package com.bank.aird.service.acceptance;

import com.bank.aird.enums.AcAcceptanceState;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.enums.AcceptGateState;

import java.time.Instant;

/**
 * AC 验收态判定内核：<b>纯静态、零 Spring 依赖、无 I/O</b>。
 *
 * <p>为什么抽成纯函数：七种输入组合里有三条只在"数据处于某个历史时刻"时才出现
 * （E/F/INCONSISTENT），靠容器与库造出来的成本远高于直接调一次函数，而造不出来的判据
 * 等于没有判据（设计 §9.1）。本类因此不接受实体、不查库，只接受已取好的标量。</p>
 *
 * <p><b>判定顺序本身就是语义</b>，顺序改了结论就变，改之前先读这五条：</p>
 * <ol>
 *   <li>{@code acceptedAt == null} 先判：没有验收动作，依据与免证都不该存在
 *       （{@link #classify} 照旧按澄清态分 A/B，不去看那些字段）；</li>
 *   <li>有有效依据 → C。<b>先于免证</b>：两者同时存在时如实显示"有依据"，
 *       免证三列只是残留数据（写路径不会产出这种组合）；</li>
 *   <li>有免证声明 → D；</li>
 *   <li>看 {@code gateAtAccept} 的历史标记：GATE_OFF → E；
 *       null 且<b>没有轮次</b> → F（机制启用前的验收，当时连轮次都没有）；
 *       null 但<b>有轮次</b> → INCONSISTENT（见第 5 条）。</li>
 *   <li>{@code GATE_ON} 却既无依据也无免证 → INCONSISTENT。<b>不许</b>把 null 归入 E
 *       （那是在没有标记的情况下推断"当时开关是关的"，违反 PRD A5）。</li>
 * </ol>
 *
 * <p><b>{@code acceptRound} 在判定里做什么</b>：它是区分"F（机制启用前完成）"与"数据自相矛盾"的唯一依据。
 * V45 之后每次验收都会同时写 {@code accept_round} 与 {@code gate_at_accept}，撤销时两者一起处理
 * （{@code gate_at_accept} 清空、{@code accept_round} 保留，但此时 {@code accepted_at} 已为 null，走第 1 条）。
 * 所以"已验收 + 有轮次 + 无开关标记"这种组合在写路径上不可达——出现即说明有人绕过了写路径。
 * 此时<b>不</b>按 F 处理：F 是一个可以解释的历史事实（当时机制还不存在），
 * 而"有轮次却没有开关标记"无法回答"当时开没开"，按不满足门禁处理才是安全方向。</p>
 */
public final class AcAcceptanceStates {

    private AcAcceptanceStates() {
    }

    /**
     * 判定一条 AC 的验收态。
     *
     * @param status           澄清状态（{@code AcStatus}）
     * @param acceptedAt       验收时间（null = 未验收）
     * @param acceptRound      最近一次验收的轮次（null = 从未验收。用来区分 F 与"自相矛盾"，
     *                         见类注释第 5 段）
     * @param activeBasisCount 当前轮<b>未作废</b>依据条数
     * @param exemptAt         免证声明时间（null = 未声明）
     * @param gateAtAccept     那次验收发生时的开关标记（null = 机制启用前）
     * @return 七态之一，永不为 null
     */
    public static AcAcceptanceState classify(AcStatus status,
                                             Instant acceptedAt,
                                             Integer acceptRound,
                                             int activeBasisCount,
                                             Instant exemptAt,
                                             AcceptGateState gateAtAccept) {
        if (acceptedAt == null) {
            return status == AcStatus.CLARIFIED
                    ? AcAcceptanceState.B_CLARIFIED_NOT_ACCEPTED
                    : AcAcceptanceState.A_NOT_CLARIFIED;
        }
        if (activeBasisCount > 0) {
            return AcAcceptanceState.C_ACCEPTED_WITH_BASIS;
        }
        if (exemptAt != null) {
            return AcAcceptanceState.D_ACCEPTED_EXEMPT;
        }
        if (gateAtAccept == AcceptGateState.GATE_OFF) {
            return AcAcceptanceState.E_ACCEPTED_GATE_OFF;
        }
        if (gateAtAccept == null) {
            // 没有开关标记时：有轮次的组合在写路径上不可达（V45 之后轮次与标记一起写），
            // 只能说明数据被人绕过写路径改过 → 宁可显示"数据异常"，也不当成可解释的历史（F）。
            return acceptRound == null
                    ? AcAcceptanceState.F_ACCEPTED_BEFORE_MECHANISM
                    : AcAcceptanceState.INCONSISTENT;
        }
        // GATE_ON 却既无依据也无免证 → 写路径本不该产出（PRD §4.0 禁令 3）。
        // 不静默归入 C/D/E：宁可显示"数据异常"，也不让一条没有依据的验收看起来合格。
        return AcAcceptanceState.INCONSISTENT;
    }

    /**
     * 门禁是否满足的唯一判据（lead 发现 1 / 设计 §5.5）。
     *
     * <p>只看态，不看依据内容、不看事实结论、不看当前开关（PRD A2 / AC12）。</p>
     *
     * @param state 验收态（null 视为不满足）
     * @return 仅 {@link AcAcceptanceState#C_ACCEPTED_WITH_BASIS} 与
     *         {@link AcAcceptanceState#D_ACCEPTED_EXEMPT} 为 true
     */
    public static boolean gateSatisfied(AcAcceptanceState state) {
        return state == AcAcceptanceState.C_ACCEPTED_WITH_BASIS
                || state == AcAcceptanceState.D_ACCEPTED_EXEMPT;
    }
}
