package com.bank.aird.dto.report;

import java.time.Instant;

/**
 * ⑧ 测试报告详情（叠加式契约：保留 {@code markdown}，新增时间与版本元数据）。
 *
 * <p><b>字段口径</b>（P1#8）：</p>
 * <ul>
 *   <li>{@code generatedAt} = {@code test_report.created_at}（真实落库时刻，<b>不用当前时间兜底</b>）；</li>
 *   <li>{@code version} = 报告版本号（v1/v2…，前端版本横幅直接读取）；</li>
 *   <li>{@code revisionNote} = 产出该版本的 {@code generation_task.revision_note}（历史数据为空则 null）；</li>
 *   <li>{@code markdown} 原样保留，老前端零改动。</li>
 * </ul>
 */
public record TestReportVO(Long id, Long requirementId, Integer version, Instant generatedAt,
                           Long generationTaskId, String revisionNote, String markdown,
                           /** v1.2：MOCK / REAL（前端徽标与签名条只读这个字段）。 */
                           String aiMode,
                           /** v1.2：产物签名（aiMode/modelName/latencyMs/promptTokens/
                            *  completionTokens/skillCode/skillVersion/generatedAt）。 */
                           java.util.Map<String, Object> signature) {
}
