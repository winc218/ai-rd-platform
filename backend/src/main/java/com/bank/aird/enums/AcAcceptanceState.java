package com.bank.aird.enums;

/**
 * AC 的验收态（六态 + 一个护栏态，纯派生、不落表）。设计 §3.1。
 *
 * <p><b>为什么比 PRD §4.0 多两个值</b>（必须写清，否则会被当成加需求或降标）：</p>
 * <ul>
 *   <li>{@link #F_ACCEPTED_BEFORE_MECHANISM}：PRD §4.5 要求"需求完成于机制启用之前 → 中性文案
 *       「未采集依据」"。若把 {@code gateAtAccept is null} 归入 {@link #E_ACCEPTED_GATE_OFF}，
 *       就是<b>在没有标记的情况下推断"当时开关是关的"</b>，直接违反 A5。</li>
 *   <li>{@link #INCONSISTENT}：PRD §4.0 禁令 3 说"GATE_ON 却无依据无免证"这种态不允许被创建，
 *       但没说"万一出现了怎么显示"。给一个显式护栏态，比让它静默落进某个看起来合格的态里安全。</li>
 * </ul>
 * <p>两态都<b>不满足</b>门禁，所以它们的存在不会放松任何东西，只会让提示更准。</p>
 *
 * <p><b>文案里用顿号而不是中点</b>：原设计（设计 §3.1）写的是「已澄清·未验收」这类 U+00B7 中点，
 * 但仓库级文案闸门 {@code support/TextInvariants.assertReadable} 的允许字符区块里没有 U+00B7
 * （只有 CJK／中文标点／全角／通用标点／圈号／箭头），照抄会让 T05 的文案断言必然红。
 * 为 6 个标签去放宽一条全仓共享的闸门不划算，所以统一改成顿号「、」。语义零变化。</p>
 *
 * <p><b>门禁的唯一判据是 {@code AcAcceptanceStates.gateSatisfied(state)}，不在本枚举里</b>
 * （lead 发现 1 / 设计 §5.5）：只有 {@link #C_ACCEPTED_WITH_BASIS} 与
 * {@link #D_ACCEPTED_EXEMPT} 满足。
 * <b>E、F 两态不满足</b>——这与 PRD §4.0 原表最后一列（"是（豁免）"）相反，
 * 是 lead 2026-11-27 的裁决：豁免 = 开启当天历史全通过 = 门禁无效。</p>
 *
 * <p><b>这里曾经有一个 {@code isGateSatisfied} 字段，已删除</b>（QA 变异发现）：
 * 它与 {@code AcAcceptanceStates.gateSatisfied} 同名同义，但在 {@code src/main} 里零调用点——
 * 把 {@link #E_ACCEPTED_GATE_OFF} 的这个布尔从 {@code false} 改成 {@code true}，
 * 27 个门禁用例全绿。也就是说它是一份<b>死口径</b>，却长在最容易被误用的位置：
 * 下一个人一句 {@code state.isGateSatisfied()} 就能把 E/F 静默放行。
 * 删除后判定只剩 {@code AcAcceptanceStates.gateSatisfied} 一个入口，别再往枚举里加第二个。</p>
 */
public enum AcAcceptanceState {

    /** 尚未在计划会澄清确认。 */
    A_NOT_CLARIFIED("未澄清", "该验收条件尚未在计划会澄清确认"),

    /** 已澄清，尚未在演示会验收确认。 */
    B_CLARIFIED_NOT_ACCEPTED("已澄清、未验收", "已澄清，尚未在演示会验收确认"),

    /** 已验收，且当前轮挂了至少一条依据。 */
    C_ACCEPTED_WITH_BASIS("已验收、有依据", "该次验收挂了至少一条依据"),

    /** 已验收，并声明了「本条不需要依据」且填写了理由。 */
    D_ACCEPTED_EXEMPT("已验收、声明免证", "该次验收声明本条不需要依据，并填写了理由"),

    /** 已验收，但那次验收发生在核验未启用期间（{@code gate_at_accept = GATE_OFF}）→ 需重新验收。 */
    E_ACCEPTED_GATE_OFF("已验收、核验未启用期间完成",
            "那次验收发生在核验未启用期间，当时不采集依据，需要在核验启用后重新验收"),

    /** 已验收，且发生在本机制上线之前（{@code gate_at_accept is null}）→ 需重新验收。 */
    F_ACCEPTED_BEFORE_MECHANISM("已验收、核验机制启用前完成",
            "那次验收发生在核验机制启用之前，当时没有采集依据，需要在核验启用后重新验收"),

    /** 数据自相矛盾：核验已启用却无依据无免证，或有轮次却没有开关标记。 */
    INCONSISTENT("数据异常",
            "该次验收的数据自相矛盾（核验已启用却既无依据也无免证声明，或缺少开关标记），"
                    + "属于数据异常，请人工核查");

    private final String label;
    private final String statement;

    AcAcceptanceState(String label, String statement) {
        this.label = label;
        this.statement = statement;
    }

    public String getLabel() {
        return label;
    }

    /** 给人看的整句说明（前端直接渲染，不得在 .tsx 里重写）。 */
    public String getStatement() {
        return statement;
    }
}
