package com.bank.aird.dto.insights;

import java.time.Instant;

/**
 * {@code GET /api/v1/insights/summary} 的响应 data。
 *
 * <p><b>{@code asOf} 是四区共用的"数据截至"时刻</b>（PRD §4.6 要求页面显示它）。
 * 一次请求里四区用同一个 {@code asOf} 计算，页面才能理直气壮地写"数据截至 X"；
 * 若每个区各取一次 {@code Instant.now()}，页面上两个数会来自不同瞬间——
 * 平时看不出来，跨零点时会出现"新建 3 个、完成 4 个"这种无法解释的组合。</p>
 *
 * <p><b>{@code scanStats}</b> 与 self-check 的 {@code windowScan} 是<b>同一个 record</b>
 * （{@link WindowScanVO}），不是两份实现——本仓反复禁止"同一件事两份口径"。</p>
 *
 * @param asOf          数据截至时刻（四区共用）
 * @param window        时间窗（含北京时间日界换算结果）
 * @param filters       筛选下拉可选项
 * @param throughput    一区
 * @param stageQuality  二区
 * @param aiExecution   三区
 * @param claimDelivery 四区
 * @param scanStats     本次请求扫描行数
 * @param banners       页面级横幅
 */
public record InsightsSummaryVO(
        Instant asOf,
        InsightsWindowVO window,
        InsightsFilterVO filters,
        ThroughputVO throughput,
        StageQualityVO stageQuality,
        AiExecutionVO aiExecution,
        ClaimDeliveryVO claimDelivery,
        WindowScanVO scanStats,
        BannersVO banners) {
}
