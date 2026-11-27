package com.bank.aird.dto.insights;

import java.time.Instant;

/**
 * 卡点滞留清单的一行（M10，卡在人工确认阶段超过阈值的需求）。
 *
 * <p><b>{@code approximate} 的含义</b>：{@code audit_log} 只保留可查范围内的流转记录
 * （{@code app.insights.stall-lookback-days}，默认 90 天）。若某需求的进入时刻早于该范围，
 * 真实等待只会更长，所以 {@code waitedDays} 是<b>下界</b>，页面要显示「≥ N 天」。
 * <b>不猜具体值</b>是 PRD 的明确要求：一个编出来的 "97 天" 比 "≥ 90 天" 更有害。</p>
 *
 * @param requirementId 需求 ID
 * @param code          需求编号
 * @param title         需求标题
 * @param status        需求状态枚举名
 * @param statusLabel   需求状态中文名
 * @param stage         所在 8 阶段名
 * @param enteredAt     进入该阶段的时刻；null = 查不到（此时 approximate=true）
 * @param waitedDays    已等待天数（{@code approximate=true} 时为下界）
 * @param approximate   是否为下界
 */
public record StalledGateItemVO(
        Long requirementId,
        String code,
        String title,
        String status,
        String statusLabel,
        String stage,
        Instant enteredAt,
        long waitedDays,
        boolean approximate) {
}
