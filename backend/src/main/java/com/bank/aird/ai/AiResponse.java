package com.bank.aird.ai;

/**
 * OpenAI 兼容 chat/completions 响应（只保留用得到的字段）。
 *
 * @param content           choices[0].message.content
 * @param promptTokens      usage.prompt_tokens（可空）
 * @param completionTokens  usage.completion_tokens（可空）
 * @param finishReason      choices[0].finish_reason（{@code length} 表示被截断）
 * @param upstreamId        上游响应 id（排障用）
 * @param upstreamModel     上游回的 model 名（可能被服务端重写，如实记录）
 * @param httpStatus        HTTP 状态码
 * @param latencyMs         本次调用耗时（不含重试退避）
 * @param startedAt         <b>真实调用开始时刻</b>（发请求前记录）。留痕的 {@code started_at}
 *                          必须用它，而不是"留痕写入的时刻"——否则一次 22 秒的调用会看起来只花了 1 毫秒
 * @param reasoningTokens   {@code usage.completion_tokens_details.reasoning_tokens}（推理模型诊断用，可空）
 */
public record AiResponse(String content, Integer promptTokens, Integer completionTokens,
                         String finishReason, String upstreamId, String upstreamModel,
                         int httpStatus, long latencyMs,
                         java.time.Instant startedAt, Integer reasoningTokens) {

    /** 输出是否被截断（JSON 必然不完整，不进重试，直接报错）。 */
    public boolean isTruncated() {
        return "length".equalsIgnoreCase(finishReason);
    }

    /** 真实结束时刻 = 开始 + 耗时（与上游返回的 latency 一致，避免 finishedAt 早于 startedAt）。 */
    public java.time.Instant finishedAt() {
        return startedAt == null ? null : startedAt.plusMillis(Math.max(0, latencyMs));
    }
}
