package com.bank.aird.dto.insights;

/**
 * 数值卡（平均交付周期、平均 approve 等待 —— 小数指标）。
 *
 * <p>比 {@link CountCardVO} 多一个 {@code sampleSize}：平均值脱离样本数没有意义，
 * "平均 3.2 天"若是 1 个样本算出来的，读者必须能看见。</p>
 *
 * @param value      本期值；null = 空态（不渲染 0.0、不渲染 NaN）
 * @param sampleSize 参与计算的样本数；null = 无样本
 * @param previous   上期值；null = 无上期
 * @param deltaText  环比短句（「较上期 −1.3 天」）；null = 不显示
 * @param emptyText  空态文案
 * @param meta       口径元数据（这类卡通常 {@code precision=偏差}）
 */
public record NumberCardVO(
        Double value,
        Long sampleSize,
        Double previous,
        String deltaText,
        String emptyText,
        MetricMetaVO meta) {
}
