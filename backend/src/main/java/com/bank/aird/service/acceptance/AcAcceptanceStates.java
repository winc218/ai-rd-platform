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
 * <p><b>判定顺序本身<b>就是</b>语义</b>，顺序改了结论就变，改之前先读这五条：</p>
 * <ol>
 *   <li>{@code acceptedAt == null} 先判：没有验收动作，依据与免证都不该存在
 *       （{@link #classify} 照旧按澄清态分 A/B，不去看那些字段）；</li>
 *   <li><b>先看"这次验收发生在开关的哪个状态下"，再看依据</b>：
 *       {@code gateAtAccept == null} → F（机制启用前，永不算达标）；{@code GATE_OFF} → E。
 *       <b>顺序不能倒</b>——先看 {@code activeBasisCount} 会留一个后门：关闭期验收的 AC（E）
 *       在门禁开启后只要补挂一条依据，就会先命中 C、判成达标，一次"补挂"把历史验收洗白。
 *       这是两层防线里的第二层（第一层是写入口拒绝给非 GATE_ON 的 AC 补挂）；</li>
 *   <li>到这里 {@code gateAtAccept} 必然是 {@code GATE_ON}：有有效依据 → C；</li>
 *   <li>否则有免证声明 → D；</li>
 *   <li>都没有 → {@link #INCONSISTENT}（写路径本不该产出，PRD §4.0 禁令 3）。</li>
 * </ol>
 *
 * <p><b>{@code acceptRound} 在判定里做什么</b>：它是"轮次与开关标记必须同进同出"的现实检查。
 * V45 之后每次验收都会同时写 {@code accept_round} 与 {@code gate_at_accept}（撤销时
 * {@code gate_at_accept} 清空、{@code accept_round} 保留，但那时 {@code accepted_at} 已为 null，
 * 走第 1 条）。所以四种组合里只有两种能解释：</p>
 * <ul>
 *   <li>{@code (无标记, 无轮次)} → {@link #F_ACCEPTED_BEFORE_MECHANISM}：机制启用前的验收，两个列都还没有；</li>
 *   <li>{@code (有标记, 有轮次)} → 按标记值分 C/D/E；</li>
 *   <li>{@code (无标记, 有轮次)} / {@code (有标记, 无轮次)} → {@link #INCONSISTENT}：
 *       写路径不可达，只可能是有人绕过写路径改了库。此时<b>不</b>按"可解释的历史"处理，
 *       因为"当时开没开"已经无法回答，按不满足门禁处理才是安全方向。</li>
 * </ul>
 */
public final class AcAcceptanceStates {

    private AcAcceptanceStates() {
    }

    /**
     * 判定一条 AC 的验收态。
     *
     * @param status           澄清状态（{@code AcStatus}）
     * @param acceptedAt       验收时间（null = 未验收）
     * @param acceptRound      最近一次验收的轮次（null = 从未验收；用来区分 F 与"自相矛盾"）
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
        // ① 先按"当时开关是什么状态"分流，再看依据——顺序即判定，见类注释第 2 条
        if (gateAtAccept == null) {
            // 机制启用前的验收：没有标记，也不该有轮次（两列同一版引入）
            return acceptRound == null
                    ? AcAcceptanceState.F_ACCEPTED_BEFORE_MECHANISM
                    : AcAcceptanceState.INCONSISTENT;
        }
        if (acceptRound == null) {
            // 有标记却没有轮次：写路径不可达（V45 之后两者一起写）
            return AcAcceptanceState.INCONSISTENT;
        }
        if (gateAtAccept == AcceptGateState.GATE_OFF) {
            // 关闭期完成的验收：**即使事后被补挂了依据，仍然是 E**（必须重新验收）。
            // 这条是"补挂洗白历史验收"这个后门的最后一道闸。
            return AcAcceptanceState.E_ACCEPTED_GATE_OFF;
        }
        // ② 到这里一定是 GATE_ON
        if (activeBasisCount > 0) {
            return AcAcceptanceState.C_ACCEPTED_WITH_BASIS;
        }
        if (exemptAt != null) {
            return AcAcceptanceState.D_ACCEPTED_EXEMPT;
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
