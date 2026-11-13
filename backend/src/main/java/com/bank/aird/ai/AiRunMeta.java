package com.bank.aird.ai;

/**
 * 一次调用的留痕元数据（对应 {@code skill_execution_log} 与 V23 新增列）。
 *
 * @param runId            留痕行 ID（{@code skill_execution_log.id}；未留痕时为 null）
 * @param mode             本次实际生效模式
 * @param modelName        实际模型名（Mock 为 {@code mock-model}，真实为配置的 model）
 * @param skillCode        Skill 编码（阶段 3 装配后有值）
 * @param skillVersion     Skill 版本（阶段 3 装配后有值）
 * @param latencyMs        端到端耗时（含重试与解析）
 * @param promptTokens     上游 prompt token（Mock 为 null）
 * @param completionTokens 上游 completion token（Mock 为 null）
 * @param finishReason     上游 finish_reason（Mock 为 null）
 * @param startedAt        <b>真实调用开始时刻</b>。留痕的 {@code started_at} 必须用它；
 *                         缺失时才由 Recorder 兜底为 now()-latencyMs
 */
public record AiRunMeta(Long runId, AiMode mode, String modelName,
                        String skillCode, String skillVersion,
                        long latencyMs, Integer promptTokens, Integer completionTokens,
                        String finishReason, java.time.Instant startedAt) {

    /** Mock 模式的元数据（无 token、无 finishReason）。 */
    public static AiRunMeta mock(String modelName, long latencyMs) {
        return new AiRunMeta(null, AiMode.MOCK, modelName, null, null, latencyMs, null, null, null,
                java.time.Instant.now().minusMillis(Math.max(0, latencyMs)));
    }

    /** Mock 模式的元数据（显式给出开始时刻）。 */
    public static AiRunMeta mock(String modelName, long latencyMs, java.time.Instant startedAt) {
        return new AiRunMeta(null, AiMode.MOCK, modelName, null, null, latencyMs, null, null, null, startedAt);
    }

    /** 追加第五条（⑤⑥⑦ 的评审调用）留痕 ID 与上游 token（保留原开始时刻）。 */
    public AiRunMeta withReview(Long reviewRunId, AiResponse reviewResponse) {
        int prompt = (promptTokens == null ? 0 : promptTokens)
                + (reviewResponse.promptTokens() == null ? 0 : reviewResponse.promptTokens());
        int completion = (completionTokens == null ? 0 : completionTokens)
                + (reviewResponse.completionTokens() == null ? 0 : reviewResponse.completionTokens());
        return new AiRunMeta(runId, mode, modelName, skillCode, skillVersion, latencyMs,
                prompt, completion, finishReason, startedAt);
    }

    /** 真实结束时刻 = 开始 + 耗时。 */
    public java.time.Instant finishedAt() {
        return startedAt == null ? null : startedAt.plusMillis(Math.max(0, latencyMs));
    }
}
