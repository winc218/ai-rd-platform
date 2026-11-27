package com.bank.aird.dto.insights;

import java.time.Instant;
import java.util.List;

/**
 * {@code GET /api/v1/insights/self-check} 的响应 data —— <b>排障入口</b>。
 *
 * <p><b>为什么独立成接口</b>（不是塞进 summary）：summary 自己坏掉时（超时 / 空数据），
 * 仍要能诊断"到底是没数据还是算错了"；它极便宜（10 个 COUNT + 2 组 MIN/MAX + 1 条 LIMIT 1），
 * 可以被运维直接 {@code curl}；全库快照部分与窗口无关，永远返回。</p>
 *
 * @param asOf               截至时刻
 * @param zoneLabel          日界时区标签，固定 {@code Asia/Shanghai}
 * @param tables             全库行数快照（PRD §4.5 场景 B 判据 + AC8 三个计数超集）
 * @param latestAudit        最新一条审计
 * @param purgeSuspected     场景 D 判定（判据本体在 {@code PurgeDetector}）
 * @param purgeEvidence      判定依据（「分支A：…」/「分支B：…」/「无」）
 * @param newestBusinessAuditAt 最近一条<b>业务</b>审计的时间（排除 DATA_PURGE）；没有为 null
 * @param dataWindow         数据自检小卡（窗口内最早/最晚记录，用于发现整体偏 8 小时）
 * @param healthWarnings     结构化告警（如「audit_log 无任何业务行」）
 * @param windowScan         仅当请求传了 windowDays 时非 null；与 summary 的 scanStats 同一实现
 */
public record SelfCheckVO(
        Instant asOf,
        String zoneLabel,
        Tables tables,
        LatestAudit latestAudit,
        boolean purgeSuspected,
        String purgeEvidence,
        Instant newestBusinessAuditAt,
        DataWindow dataWindow,
        List<String> healthWarnings,
        WindowScanVO windowScan) {

    /**
     * 全库行数快照（10 张表）。
     *
     * @param requirement       需求数
     * @param stageApproval     审批留痕数
     * @param auditLog          审计数
     * @param businessAuditLog  业务审计数（{@code action <> 'DATA_PURGE'}）
     * @param dataPurgeAudit    清除动作审计数（{@code action = 'DATA_PURGE'}）
     * @param skillExecutionLog AI 留痕数
     * @param generationTask    生成任务数
     * @param codeGenTask       编码任务数
     * @param stageBlockRecord  阻断记录数
     * @param testReportIngest  报告回执数
     */
    public record Tables(
            long requirement,
            long stageApproval,
            long auditLog,
            long businessAuditLog,
            long dataPurgeAudit,
            long skillExecutionLog,
            long generationTask,
            long codeGenTask,
            long stageBlockRecord,
            long testReportIngest) {
    }

    /**
     * 最新一条审计。
     *
     * @param action        动作名；无审计时 null
     * @param requirementId 关联需求；可为 null
     * @param createdAt     时间；无审计时 null
     */
    public record LatestAudit(String action, Long requirementId, Instant createdAt) {
    }

    /**
     * 数据自检小卡。
     *
     * <p><b>{@code skewHint} 是这块存在的理由</b>：存储时区与页面时区不一致（整体偏 8 小时）
     * 无法在代码层自动发现（那需要改 {@code jdbc.time_zone}，属本轮禁区）。
     * 所以把"最早一条记录的时间"摆在人眼前——客户一看"这跟我第一次用的时间差了整 8 小时"，
     * 就能报给我们，而不是永远不知道自己看到的日报是错的。</p>
     *
     * @param skillLogEarliest AI 留痕最早 {@code started_at}
     * @param skillLogLatest   AI 留痕最晚 {@code started_at}
     * @param skillLogCount    AI 留痕总数
     * @param auditEarliest    审计最早 {@code created_at}
     * @param auditLatest      审计最晚 {@code created_at}
     * @param auditCount       审计总数
     * @param skewHint         固定说明文案（人话解释"如果差整 8 小时意味着什么"）
     */
    public record DataWindow(
            Instant skillLogEarliest,
            Instant skillLogLatest,
            long skillLogCount,
            Instant auditEarliest,
            Instant auditLatest,
            long auditCount,
            String skewHint) {
    }
}
