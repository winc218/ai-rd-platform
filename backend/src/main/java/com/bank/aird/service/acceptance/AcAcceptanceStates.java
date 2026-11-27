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
 * <p><b>判定顺序本身就是语义</b>，顺序改了结论就变，改之前先读这四条：</p>
 * <ol>
 *   <li>{@code acceptedAt == null} 先判：没有验收动作，依据与免证都不该存在
 *       （{@link #classify} 照旧按澄清态分 A/B，不去看那些字段）；</li>
 *   <li>有有效依据 → C。<b>先于免证</b>：两者同时存在时如实显示"有依据"，
 *       免证三列只是残留数据（写路径不会产出这种组合）；</li>
 *   <li>有免证声明 → D；</li>
 *   <li>看 {@code gateAtAccept} 的历史标记：GATE_OFF → E，null → F，GATE_ON → INCONSISTENT。
 *       <b>不许</b>把 null 归入 E（那是在没有标记的情况下推断"当时开关是关的"，违反 PRD A5）。</li>
 * </ol>
 */
public final class AcAcceptanceStates {

    private AcAcceptanceStates() {
    }

    /**
     * 判定一条 AC 的验收态。
     *
     * @param status           澄清状态（{@code AcStatus}）
     * @param acceptedAt       验收时间（null = 未验收）
     * @param acceptRound      最近一次验收的轮次（null = 从未验收；本方法不据此改判，
     *                         保留入参是为了让调用点与设计 §3.1 的签名一致、并便于排障日志）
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
            // PRD §4.5：中性文案，不警示。这里的 null 是"当时的开关状态无可查标记"，
            // 不是"当时是关的"——所以不能并进 E（A5）。
            return AcAcceptanceState.F_ACCEPTED_BEFORE_MECHANISM;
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
