package com.bank.aird.repository.insights;

import java.time.Instant;

/**
 * 审计流转投影行（Q-AUDIT）—— 阶段停留时长（M5）与卡点进入时刻（M10）的唯一数据源。
 *
 * <p>{@code audit_log} 是本仓唯一记录"从哪个阶段流转到哪个阶段"的表
 * （{@code stage_from} / {@code stage_to}），所以"某需求在某阶段停了多久"
 * 只能由相邻两条审计的 {@code createdAt} 之差算出来。</p>
 *
 * <p><b>为什么不需要 {@code stageFrom}</b>：停留发生在 {@code stageTo} 那一段
 * （进了这个阶段、直到下一条审计把它带走）。所以"上一跳的 stageTo"就是"当前停留的阶段"，
 * {@code stageFrom} 是冗余的，投影它只会让人误以为要看它。</p>
 *
 * @param requirementId 需求 ID
 * @param stageTo       流转后的阶段名（{@code RequirementStatus} 名；BLOCKED/终态为 null 的场景由查询过滤掉）
 * @param createdAt     本条审计时间
 */
public record AuditHopRow(
        Long requirementId,
        String stageTo,
        Instant createdAt) {
}
