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

    /** 解析结果。level：命中降级级别 L1~L5；degraded：是否降级；needsHumanConfirm：是否需人工确认。 */
    record ParsedJson(String json, int level, boolean degraded, boolean needsHumanConfirm) {
    }
}
