package com.bank.aird.enums;

/**
 * 「这次验收动作发生时，核验开关是开还是关」的历史标记（{@code acceptance_criteria.gate_at_accept}）。
 *
 * <p><b>这一列的意义是"标记而非推断"</b>（PRD A5 / 设计 §5.5）：
 * 关闭态完成验收的 AC（E 态）与机制启用前完成的（F 态）在门禁开启后都<b>不满足</b>门禁，
 * 必须重新走一次带依据的验收。而"当时开没开"只能靠这次验收自己写下的标记来判断——
 * 靠时间戳、靠读当前配置都是在没有证据的情况下猜。</p>
 *
 * <p><b>null 的语义是"本版之前的验收"</b>，<b>不是</b>"门禁关闭"：机制还没上线时
 * 没有任何可查标记。null 与 {@link #GATE_OFF} 是两种不同的历史处境
 * （前者"不知道"，后者"知道当时是关的"），对应界面上的中性文案与待办文案。</p>
 */
public enum AcceptGateState {

    /** 本次验收发生在核验已启用时（此时必然带依据或免证声明，否则写路径会拒绝）。 */
    GATE_ON("核验已启用"),

    /** 本次验收发生在核验未启用时：不采集依据，开启后需要重新验收。 */
    GATE_OFF("核验未启用");

    private final String label;

    AcceptGateState(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
