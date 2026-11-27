package com.bank.aird.repository.insights;

import java.time.Instant;

/**
 * AI 调用投影行（Q-AI）—— 三区 M11~M16 的全部取数。
 *
 * <p><b>数值字段一律用包装类型（{@link Integer}），不许改成 {@code int}</b>。
 * 这不是风格问题：{@code prompt_tokens} / {@code completion_tokens} 大量为 null
 * （Mock 恒 null，见 {@code AiRunMeta.mock()}；鉴权/连接/超时类失败没有响应体也 null，
 * 见 {@code AiRunRecorder} 的失败路径）。用基本类型时，只要窗口内有一行 null，
 * <b>整个查询</b>就在构造器里抛异常——页面报"加载失败"，而真正的原因只是"有一行没 token"。
 * {@code latencyMs} 同理（未完成的执行可能还没写延迟）。</p>
 *
 * <p><b>绝不投影三个 LONGTEXT</b>（{@code rendered_prompt} / {@code structured_output_json} /
 * {@code exec_result_json}，{@code V1:352-357}）：{@code AuditLogService.java:37-39} 记的
 * L 档 OOM 根因就是这三列（30 万行 81.5 MB）。</p>
 *
 * @param requirementId    需求 ID（三区按计划筛选时用它反查）
 * @param stage            Skill 阶段名（11 阶段口径，{@code skill_execution_log.stage}）
 * @param startedAt        开始时间（Q-AI 的时间窗谓词列，走 V44 的 idx_sel_started）
 * @param aiMode           调用模式 REAL / MOCK；<b>null 即 UNKNOWN</b>（前端与指标都按 UNKNOWN 归并）
 * @param execStatus       执行状态（SUCCESS / DEGRADED / VALIDATION_FAILED / FAILED…，见 {@code AiRunRecorder}）
 * @param modelName        模型名（M14 分布维度；null 表示未记录）
 * @param latencyMs        单次耗时（毫秒，M13 平均延迟的样本）
 * @param promptTokens     输入 token（仅真实模型且上游返回 usage 时有值）
 * @param completionTokens 输出 token（同上）
 */
public record AiRow(
        Long requirementId,
        String stage,
        Instant startedAt,
        String aiMode,
        String execStatus,
        String modelName,
        Integer latencyMs,
        Integer promptTokens,
        Integer completionTokens) {
}
