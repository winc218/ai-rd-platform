package com.bank.aird.dto.ai;

import java.time.Instant;

/**
 * AI 执行记录（{@code GET /api/v1/ai/executions}）。
 *
 * <p><b>永不返回</b>：任何请求头、任何 API Key 片段。列表不回大字段（{@code renderedPrompt} /
 * {@code structuredOutputJson} 为 null），详情才回且截断。</p>
 *
 * @param stageName        阶段中文名
 * @param skillCode        Skill 编码（v1.2 起有值）
 * @param skillVersion     Skill 版本
 * @param aiMode           MOCK / REAL（前端徽标只读这个字段，不自行推断）
 * @param needsHumanConfirm 解析链判定需人工核对（L4/L5）
 * @param promptTokens     上游 prompt token（Mock 为 null）
 * @param completionTokens 上游 completion token（Mock 为 null）
 * @param finishReason     {@code length} 表示被截断
 * @param errorCode        失败分类码（枚举名，机器判据）
 * @param errorMessage     失败原因（中文人话，已脱敏）；与 errorCode 互补：
 *                         errorCode 给程序分流，errorMessage 给人看「到底为什么失败」
 * @param specVersion      该 AI 产物针对的需规版本；{@code null} = 本次调用与文档版本无关或写的人拿不到
 * @param retried          是否靠重试才拿到产物；{@code null} = 写的人没记（<b>不是</b>{@code false}）
 */
public record AiExecutionVO(
        Long id,
        String stage,
        String stageName,
        String skillCode,
        String skillVersion,
        String modelName,
        String aiMode,
        String execStatus,
        Integer parseLevel,
        String parseLevelState,
        Boolean needsHumanConfirm,
        String needsHumanConfirmState,
        Integer latencyMs,
        Long parseCostMs,
        Integer promptTokens,
        Integer completionTokens,
        String finishReason,
        String errorCode,
        String errorMessage,
        Integer specVersion,
        Boolean retried,
        Integer round,
        Instant startedAt,
        Instant finishedAt,
        String renderedPrompt,
        boolean promptTruncated,
        String structuredOutputJson,
        boolean outputTruncated) {
}
