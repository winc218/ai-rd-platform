package com.bank.aird.dto.insights;

/**
 * 阶段停留 Top-N 的一行（M5）。
 *
 * <p><b>{@code openSegments} 必须单独给出</b>：平均值里混着"已经走完的段"和"到现在还卡着的段"，
 * 读者需要知道这个均值有多少是被"还在等"的样本拉高的。页面在均值旁写
 * 「含 N 条仍在停留中的段」用的就是它（T05 的 {@code dwellNote} 也来自同源计数）。</p>
 *
 * @param stage        阶段名
 * @param label        中文名
 * @param order        阶段序号 1..8
 * @param avgDays      平均停留天数（含未结束段，按截至时刻截断）
 * @param sampleSize   参与计算的段数
 * @param openSegments 其中尚未结束的段数
 */
public record DwellRowVO(
        String stage,
        String label,
        int order,
        double avgDays,
        long sampleSize,
        long openSegments) {
}
