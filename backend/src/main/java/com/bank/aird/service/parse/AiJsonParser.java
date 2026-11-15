package com.bank.aird.service.parse;

/**
 * AI 结构化输出容错解析器（预留接口）。
 *
 * <p>对齐 07 §26（#5：内网模型不支持结构化 JSON）：Prompt 强化 + L1~L5 逐级降级 + 修复重试 + 质量标记。
 * <b>本接口仅由 T01 预留，具体实现（ResilientJsonParser / ParseQualityRecorder）在 T11 落地。</b></p>
 */
public interface AiJsonParser {

    /**
     * 解析 AI 原始输出为结构化 JSON。
     *
     * @param rawOutput 模型原始文本输出
     * @param targetHint 目标类型提示（可空）
     * @return 解析结果（含命中级别与质量标记）
     */
    ParsedJson parse(String rawOutput, Class<?> targetHint);

    /**
     * 解析结果。level：命中降级级别 L1~L5；degraded：是否降级。
     *
     * <p><b>{@code needsHumanConfirm} 是 Boolean 不是 boolean</b>：它有三个取值，不是一个开关。
     * {@code TRUE} = 要人工确认（L3 起）；{@code FALSE} = 算过了，不用确认（L1/L2）；
     * {@code null} = <b>没人问过</b>（本阶段根本不走解析链，例如 ② 需规生成、⑪ 测试报告这类纯文本输出）。
     *
     * <p>原来这里是 {@code boolean}，第三个取值装不进去，只能落成 {@code false}，
     * 于是「不知道」被永久写成「我确认过，不需要」——下游门禁和页面都在读这一个值。
     *
     * <p>本类全仓只有一个构造点（{@link ResilientJsonParser}），读取点却有十几个；
     * 把语义压在类型上，改的时候编译器才会逼着每个读取点做选择。
     */
    record ParsedJson(String json, int level, boolean degraded, Boolean needsHumanConfirm) {
    }
}
