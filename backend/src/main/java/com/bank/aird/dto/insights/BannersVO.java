package com.bank.aird.dto.insights;

import java.time.Instant;

/**
 * 页面级横幅（A/B/D 三类）—— <b>全是"要显示什么"的决定，前端不判业务</b>。
 *
 * <p>前端只按布尔渲染。任何"这两个数加起来等于那个数"的判断都不许写在页面上：
 * 判据一旦进了前端，服务端改了判据页面不会跟着变，而且没法在接口层断言。</p>
 *
 * @param emptyDatabase        场景B：整库没有任何业务数据（三个计数与审计都为空）
 * @param purgeSuspected       场景D：清除后审计缺失（{@code PurgeDetector} 的双分支判据）
 * @param purgeCounts          AC8 要求三个计数<b>同屏</b>给出，用户才能对上号
 * @param auditPurgeDetectedAt 最新一条 {@code DATA_PURGE} 审计的时间；没有则 null
 */
public record BannersVO(
        boolean emptyDatabase,
        boolean purgeSuspected,
        PurgeCountsVO purgeCounts,
        Instant auditPurgeDetectedAt) {

    /**
     * AC8 要求的三个计数。
     *
     * <p>为什么是这三个：用户看到"疑似清过库"的横幅时，第一反应是"那我还剩什么"。
     * 需求数回答"业务数据在不在"，审批数回答"流程留痕在不在"，审计数回答"我凭什么判断"。</p>
     *
     * @param requirement    {@code requirement} 行数
     * @param stageApproval  {@code stage_approval} 行数
     * @param auditLog       {@code audit_log} 行数
     */
    public record PurgeCountsVO(long requirement, long stageApproval, long auditLog) {
    }
}
