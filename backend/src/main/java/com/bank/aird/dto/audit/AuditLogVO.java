package com.bank.aird.dto.audit;

import java.time.Instant;

/**
 * 审计日志行视图（处方 1 / 审计页只读列表）。
 *
 * <p>{@code stageFrom}/{@code stageTo} 保留原始枚举名；{@code stageFromLabel}/{@code stageToLabel}
 * 由<b>服务端</b>解析（前端不再维护映射）：</p>
 * <ol>
 *   <li>{@code action} 以 {@code CODEGEN} 开头 → 先按 {@code CodeGenStatus} 解析；</li>
 *   <li>否则先按 {@code RequirementStatus} 解析，再回落 {@code CodeGenStatus}；</li>
 *   <li>都解析不到 → null（前端显示原始值）。</li>
 * </ol>
 *
 * <p>{@code detailJson} 原样保留兼容既有消费者，审计页不展示、不展开。</p>
 */
public record AuditLogVO(Long id, Long requirementId, Long actorId, String actorName, String action,
                         String stageFrom, String stageTo, String stageFromLabel, String stageToLabel,
                         String detailJson, Instant createdAt) {
}
