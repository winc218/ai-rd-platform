package com.bank.aird.dto.insights;

import java.util.List;

/**
 * 四区：认领与交付（M18–M20）。
 *
 * @param approveWait     M18 approve 平均等待（偏差：REWAIT 会重置起点 → 偏短）
 * @param longestWaiting  M19 已等待最久 Top5（快照）
 * @param mergeDuration   M20 到合并耗时——恒定不可用（无 {@code merged_at} 列）
 */
public record ClaimDeliveryVO(
        ApproveWaitVO approveWait,
        LongestWaitingVO longestWaiting,
        AiExecutionVO.UnavailableVO mergeDuration) {

    /**
     * M18 approve 平均等待。
     *
     * <p><b>偏短的原因</b>：{@code CodeGenClaimService.java:248} 在 REWAIT 时把
     * {@code approve_waiting_since} 重置为 now，异常发生前已经等的那一段被抹掉。
     * 仍在等的任务右删失（没有终点），只进 M19 不进这里。</p>
     *
     * @param avgDays         平均等待天数；无样本 → null
     * @param sampleSize      样本数
     * @param previousAvgDays 上期均值
     * @param deltaText       环比短句
     * @param emptyText       空态文案
     * @param meta            口径元数据
     */
    public record ApproveWaitVO(
            Double avgDays,
            long sampleSize,
            Double previousAvgDays,
            String deltaText,
            String emptyText,
            MetricMetaVO meta) {
    }

    /**
     * M19 已等待最久 Top5。
     *
     * @param items     最多 5 条，按等待天数降序
     * @param emptyText 空态文案
     * @param meta      口径元数据
     */
    public record LongestWaitingVO(List<Row> items, String emptyText, MetricMetaVO meta) {

        /**
         * 一条待认领任务。
         *
         * @param codeGenTaskId   编码任务 ID（页面跳转用）
         * @param requirementId   需求 ID
         * @param requirementCode 需求编号；需求已被清时可为 null
         * @param waitedDays      已等待天数
         * @param mrUrl           MR 链接；还没开 MR 时为 null
         * @param leaderId        牵头人；未解析出来时为 null
         */
        public record Row(
                Long codeGenTaskId,
                Long requirementId,
                String requirementCode,
                long waitedDays,
                String mrUrl,
                Long leaderId) {
        }
    }
}
