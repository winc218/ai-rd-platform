package com.bank.aird.ai;

/**
 * 三态取值与推导的<b>唯一出口</b>。
 *
 * <p><b>为什么要有这个类</b>：{@code parseLevel} / {@code needsHumanConfirm} 从两态变三态之后，
 * 「null 是什么」「什么时候该是 {@code NOT_APPLICABLE}」这套判断会在写侧（{@link AiRunRecorder}）、
 * 读侧（{@link AiRunQueryService}）、门面（{@code SpecDocService}）三处各出现一次。
 * 三处各写一遍 switch，迟早有一处写反——而且三处都「看起来对」。</p>
 *
 * <p>这里只放<b>取值常量和纯推导</b>，没有分支依赖仓库、不碰数据源：门禁读库、面板读门面，
 * 这是设计上要分开放的两件事，但「一个级别该贴什么状态」只能有一个答案。</p>
 */
public final class AiThreeState {

    private AiThreeState() {
    }

    /** 真的走了解析链并得出级别。 */
    public static final String APPLIED = "APPLIED";
    /** 该阶段根本没有解析链（②⑪ 纯文本、④ 结构化适配）——写的人明确知道。 */
    public static final String NOT_APPLICABLE = "NOT_APPLICABLE";
    /** 不知道：链跑了没跑出级别，或者写的人压根没写。 */
    public static final String UNKNOWN = "UNKNOWN";

    /** {@code needsHumanConfirm} 有明确结论（true 或 false）。 */
    public static final String DECIDED = "DECIDED";

    /**
     * 解析级别状态（写侧，成功路径）。
     *
     * <p>成功路径传 null 的只有 ②⑪④：写的人<b>明确知道</b>自己没进解析链 → {@code NOT_APPLICABLE}。</p>
     */
    public static String parseStateOfSuccess(Integer parseLevel) {
        return parseLevel != null ? APPLIED : NOT_APPLICABLE;
    }

    /**
     * 解析级别状态（写侧，失败路径）。
     *
     * <p>失败路径的 null 是「链跑了、没跑出级别」→ {@code UNKNOWN}。
     * 与成功路径故意分开：同一个 null 在两处意思不同，合并就会把失败行贴成
     * 「不在这条链上」，比不写还糟。</p>
     */
    public static String parseStateOfFailure(Integer parseLevel) {
        return parseLevel != null ? APPLIED : UNKNOWN;
    }

    /**
     * 「需人工确认」状态：<b>全项目唯一的推导出口</b>，读库（留痕行）与读门面（{@code AiResult}）都走这里。
     *
     * <p><b>为什么只有一个方法、没有「门面专用」重载</b>：曾经有过一个
     * {@code confirmStateOf(Boolean)} 的单参重载，它把 {@code null} 一律判成
     * {@code NOT_APPLICABLE}（「该阶段没有解析链」）。在那一天它的每个调用点都确实只传
     * 「没有解析链」的阶段，所以它是对的——<b>而它分不出「不适用」和「不知道」</b>，
     * 因为区分这两者需要的事实（本行/本次的解析级别状态）根本没有进参数表。
     * 那种「今天对、靠调用点集合守住」的代码，正是这一整轮在清的病：门面多接一个
     * 「跑了链但没得出级别」的阶段，它就会把缺陷贴成「设计如此」，且没有任何一处会报错。</p>
     *
     * <p>所以这里不是加注释提醒，是把前提挪进签名：<b>不传解析级别状态就调不到这个方法</b>。
     * 调用方要给出 {@code NOT_APPLICABLE} 就必须先证明自己有依据（写侧 {@link #parseStateOfSuccess} /
     * {@link #parseStateOfFailure}）；给不出就只能是 {@code UNKNOWN}。</p>
     *
     * @param flag            {@code exec_result_json.needsHumanConfirm} 或 {@code AiResult.needsHumanConfirm()}；
     *                        非 {@code Boolean}（含 {@code null}、键缺失）= 写的人没说
     * @param parseLevelState 同一行（或同一次调用）的解析级别状态，用来区分「不适用」和「不知道」
     */
    public static String confirmStateOf(Object flag, String parseLevelState) {
        if (flag instanceof Boolean) {
            return DECIDED;
        }
        // 没写结论。这时唯一能区分「不适用」与「漏写」的证据，是同一处事实里的解析级别状态：
        // 该阶段本来就不产生级别（②⑪④）→ 不适用；否则链路本该给结论 → UNKNOWN（真漏写）。
        return NOT_APPLICABLE.equals(parseLevelState) ? NOT_APPLICABLE : UNKNOWN;
    }
}
