package com.bank.aird.dto.insights;

import java.time.Instant;

/**
 * 本次请求实际扫描了多少行（summary 的 {@code scanStats} 与 self-check 的 {@code windowScan} 共用）。
 *
 * <p><b>为什么要有这个块</b>：本设计把 5 个筛选全放在内存里做（不下推 SQL），
 * 代价是"筛选不减少扫描量"。这个块就是把这个代价<b>暴露出来</b>：
 * 页面提示"数据量大、可能变慢"的依据是它，客户决定"该缩短窗口还是该归档"的依据也是它。
 * 没有它，慢查询只能表现为"页面卡"，没人知道该归档哪张表。</p>
 *
 * <p><b>6 项都要给，不能只给 AI 那一项</b>：{@code audit_log} 有过 30 万行 / 81.5 MB 的
 * OOM 前科（{@code AuditLogService.java:37-39}），{@code stage_approval} 在长周期需求上
 * 同样会堆。只盯 AI 表会漏掉这两类膨胀。</p>
 *
 * @param windowDays      窗口天数（-1 表示"未按窗口统计"，当前仅在 self-check 的语义里出现）
 * @param fromInclusive   窗口下界
 * @param toExclusive     窗口上界
 * @param aiRows          Q-AI 命中行数（{@code skill_execution_log}）
 * @param approvalRows    Q-APPR-WIN 命中行数（{@code stage_approval} 窗口内）
 * @param auditRows       Q-AUDIT 命中行数（{@code audit_log}，含回溯段）
 * @param claimRows       Q-CLAIM 命中行数（{@code code_gen_task} 有认领状态的行）
 * @param reqRows         Q-REQ 命中行数（{@code requirement} 在办 + 窗口内新建）
 * @param ingestRows      Q-INGEST 命中行数（{@code test_report_ingest}，M9 候选需求的回执）
 * @param slowWarning     任一行数超阈值 → true
 * @param slowWarningText 指出<b>是哪一类</b>超了（含表名与行数），null 表示无警告
 */
public record WindowScanVO(
        int windowDays,
        Instant fromInclusive,
        Instant toExclusive,
        long aiRows,
        long approvalRows,
        long auditRows,
        long claimRows,
        long reqRows,
        long ingestRows,
        boolean slowWarning,
        String slowWarningText) {
}
