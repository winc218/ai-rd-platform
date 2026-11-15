package com.bank.aird.ai;

/**
 * 门面返回：产物 + 留痕元数据 + 解析可信度。
 *
 * <p><b>为什么这两个字段是可空的（而不是 0/false）</b></p>
 *
 * <ul>
 *   <li>{@code parseLevel}：级别只有 L1~L5，<b>0 从来不是合法值</b>。以前用它表示「没有解析链」，
 *       于是 ②⑪ 的「没走解析」和 ④ 的「写死一个 1」在库里长得一样，谁都分不出来。
 *       {@code null} 才是「没有级别」的真话。</li>
 *   <li>{@code needsHumanConfirm}：{@code false} 是「知道、不需要」，{@code null} 是「不知道」。
 *       压成一个 {@code false} 之后，fail-closed 的门禁只能读到「不需要」——两种否定被合并成了一种。</li>
 * </ul>
 *
 * <p>这两个字段的可空性是 <b>语义要求</b>，不是代码风格：调用方靠 {@code null} 判断「写的人有没有说」。</p>
 *
 * @param value             产物本体
 * @param meta              留痕元数据（模式/模型/耗时/token）
 * @param needsHumanConfirm 解析链判定「需人工确认」（L4/L5 命中）；{@code null} = 不适用/不知道
 * @param parseLevel        解析命中级别 L1~L5；{@code null} = 本阶段不产生级别
 * @param <T>               产物类型
 */
public record AiResult<T>(T value, AiRunMeta meta, Boolean needsHumanConfirm, Integer parseLevel) {

    /**
     * 无解析链的产物（② 需规、⑪ 测试报告等纯文本阶段）。
     *
     * <p>{@code of()} 走的是「确定不适用」这条语义：调用方明确知道自己没进解析链，
     * 所以级别和「需人工确认」都是 {@code null}（不适用），而不是 {@code 0}/{@code false}
     * （那会被读成「解析过了，结果是 L0、不需要确认」）。</p>
     */
    public static <T> AiResult<T> of(T value, AiRunMeta meta) {
        return new AiResult<>(value, meta, null, null);
    }

    /** 本次是否走真实模型。 */
    public boolean isReal() {
        return meta != null && meta.mode() == AiMode.REAL;
    }
}
