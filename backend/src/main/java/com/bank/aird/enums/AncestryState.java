package com.bank.aird.enums;

/**
 * 两个提交之间的<b>祖先关系</b>（E4 的唯一合法依据）。
 *
 * <p><b>为什么必须有这个枚举，而不能用 compare 的变更文件数来推</b>：compare 算的是"两点之间的差异"，
 * <b>与方向无关</b>——报告提交比代码提交早时，`compare(code → report)` 照样返回一堆 diff。
 * 用它判"报告在后"，会在方向完全相反的情况下给出 E4，界面上还带着一堆"证据"（文件列表），
 * 比没有证据更糟。</p>
 *
 * <p><b>{@link #UNKNOWN} 与 {@link #NOT_DESCENDANT} 必须分开</b>：前者是"没查到"，后者是"查到了不是"。
 * 混起来会让人去查一个可能根本没问题的分支（本仓已经栽过同类坑：`changedCount=null` vs `0`）。</p>
 */
public enum AncestryState {

    /** 未查或查询失败——<b>不是</b>"报告在先"。 */
    UNKNOWN("未判定"),

    /** 报告所在提交是被验提交的<b>严格后代</b>（GitHub `status=ahead`）。 */
    DESCENDANT("报告提交在被验提交之后"),

    /** 明确查到不是后代（`behind` / `diverged`）。 */
    NOT_DESCENDANT("报告提交不在被验提交之后"),

    /** 两个提交是同一个（`identical`）：无法证明先后。 */
    SAME_COMMIT("报告与代码是同一提交"),

    /** 该托管平台没有这项能力（GitLab 本期）。 */
    UNSUPPORTED("该平台不支持祖先关系查询");

    private final String label;

    /**
     * 占位：平台有能力探测，但这次没做（E3 没成立，或 V41 之前的行）。
     *
     * <p>与「未判定」不是一回事：「未采集」是没去查，「未判定」是查了没结论。</p>
     */
    public static final String NOT_COLLECTED = "未采集";

    /** 占位：该阶段没有报告通道，祖先关系在语义上不存在。 */
    public static final String NOT_APPLICABLE = "不适用";

    AncestryState(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    /** 是否构成 E4 所需的「严格后代」。 */
    public boolean isStrictDescendant() {
        return this == DESCENDANT;
    }
}
