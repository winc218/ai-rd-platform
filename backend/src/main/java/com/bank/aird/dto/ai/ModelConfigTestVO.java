package com.bank.aird.dto.ai;

/**
 * 模型连通性测试结果（{@code POST /api/v1/model-configs/{id}/test}）。
 *
 * <p><b>不落库</b>：测试结果只反映"这一刻能不能连通"，不写回 {@code model_config}
 * ——否则"测通过一次"会被当成持久状态，掩盖之后 key 失效。</p>
 *
 * @param ok         是否连通
 * @param latencyMs  耗时
 * @param model      模型名
 * @param errorCode  失败时的错误分类（AI_AUTH / AI_TIMEOUT / ...）
 * @param message    失败时的用户文案（已脱敏）
 */
public record ModelConfigTestVO(boolean ok, long latencyMs, String model,
                                String errorCode, String message) {
}
