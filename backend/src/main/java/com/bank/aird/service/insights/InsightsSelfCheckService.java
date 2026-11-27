package com.bank.aird.service.insights;

import com.bank.aird.dto.insights.SelfCheckVO;
import com.bank.aird.dto.insights.WindowScanVO;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.StageBlockRecordRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 全库行数快照 + 清除后审计缺失判定（{@code summary.banners} 与 T04 的 {@code /self-check} 共用）。
 *
 * <p><b>为什么现在（T03）就有这个类</b>：{@code summary} 的 {@code banners} 需要
 * "库是不是空的"（场景 B）与"是不是被清除过"（场景 D）这两个结论。若在
 * {@code InsightsSummaryService} 里现算一遍，T04 的 {@code /self-check} 会再算一遍——
 * 那就是本仓反复禁止的"同一件事两份口径"。所以<b>计数只在这里算一次</b>：
 * T03 先落地"计数 + 判定"，T04 再在同一个类上补"窗口扫描 / 健康告警 / 接口"。</p>
 *
 * <p><b>成本</b>：10 个 {@code COUNT} + 1 条 {@code LIMIT 1}。全部走既有索引或小表，
 * 可以随每次 {@code summary} 一起跑（设计 §2.3 已论证它"极便宜"）。
 * {@code audit_log} 的计数走 {@code idx_al_action_created}（V22:14）。</p>
 */
@Component
public class InsightsSelfCheckService {

    private final RequirementRepository requirementRepository;
    private final StageApprovalRepository stageApprovalRepository;
    private final AuditLogRepository auditLogRepository;
    private final SkillExecutionLogRepository skillExecutionLogRepository;
    private final GenerationTaskRepository generationTaskRepository;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final StageBlockRecordRepository stageBlockRecordRepository;
    private final TestReportIngestRepository testReportIngestRepository;
    private final InsightsRowLoader insightsRowLoader;

    /**
     * @param requirementRepository       需求表计数
     * @param stageApprovalRepository     审批表计数
     * @param auditLogRepository          审计计数 + 最新一条 + MIN/MAX
     * @param skillExecutionLogRepository AI 留痕计数 + MIN/MAX
     * @param generationTaskRepository    生成任务计数（分支 B 的锚）
     * @param codeGenTaskRepository       编码任务计数（场景 B 的空库判定）
     * @param stageBlockRecordRepository  阻断记录计数
     * @param testReportIngestRepository  报告回执计数
     * @param insightsRowLoader           可选的窗口扫描（与 summary 的 scanStats 同一实现）
     */
    public InsightsSelfCheckService(RequirementRepository requirementRepository,
                                    StageApprovalRepository stageApprovalRepository,
                                    AuditLogRepository auditLogRepository,
                                    SkillExecutionLogRepository skillExecutionLogRepository,
                                    GenerationTaskRepository generationTaskRepository,
                                    CodeGenTaskRepository codeGenTaskRepository,
                                    StageBlockRecordRepository stageBlockRecordRepository,
                                    TestReportIngestRepository testReportIngestRepository,
                                    InsightsRowLoader insightsRowLoader) {
        this.requirementRepository = requirementRepository;
        this.stageApprovalRepository = stageApprovalRepository;
        this.auditLogRepository = auditLogRepository;
        this.skillExecutionLogRepository = skillExecutionLogRepository;
        this.generationTaskRepository = generationTaskRepository;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.stageBlockRecordRepository = stageBlockRecordRepository;
        this.testReportIngestRepository = testReportIngestRepository;
        this.insightsRowLoader = insightsRowLoader;
    }

    /**
     * 最新一条审计（供 {@code latestAudit} 展示）。
     *
     * @param action       动作名；无审计时 null
     * @param requirementId 关联需求；可为 null
     * @param createdAt    时间；无审计时 null
     */
    public record AuditRef(String action, Long requirementId, Instant createdAt) {

        /** 全空的"没有审计"值。 */
        public static final AuditRef NONE = new AuditRef(null, null, null);
    }

    /**
     * 全库行数快照。
     *
     * @param requirement       {@code requirement} 行数
     * @param stageApproval     {@code stage_approval} 行数
     * @param auditLog          {@code audit_log} 行数
     * @param businessAuditLog  {@code audit_log} 中 {@code action <> 'DATA_PURGE'} 的行数
     * @param dataPurgeAudit    {@code audit_log} 中 {@code action = 'DATA_PURGE'} 的行数
     * @param skillExecutionLog {@code skill_execution_log} 行数
     * @param generationTask    {@code generation_task} 行数
     * @param codeGenTask       {@code code_gen_task} 行数
     * @param stageBlockRecord  {@code stage_block_record} 行数
     * @param testReportIngest  {@code test_report_ingest} 行数
     * @param latestAudit       最新一条审计
     */
    public record Snapshot(long requirement,
                           long stageApproval,
                           long auditLog,
                           long businessAuditLog,
                           long dataPurgeAudit,
                           long skillExecutionLog,
                           long generationTask,
                           long codeGenTask,
                           long stageBlockRecord,
                           long testReportIngest,
                           AuditRef latestAudit) {

        /**
         * 场景 B：整库没有任何业务数据。
         *
         * <p>判据刻意<b>不含</b> {@code audit_log}：只有审计、没有业务数据的库不是"空库"，
         * 它更可能是"数据被删了但审计还在"——那种情况该走场景 D 的推断，不该显示"欢迎使用"。</p>
         *
         * @return 空库为 true
         */
        public boolean emptyDatabase() {
            return requirement == 0L && stageApproval == 0L && skillExecutionLog == 0L
                    && generationTask == 0L && codeGenTask == 0L && stageBlockRecord == 0L
                    && testReportIngest == 0L;
        }

        /**
         * 场景 D：疑似清除后审计缺失（判据本体在 {@link PurgeDetector}）。
         *
         * @return 命中任一分支为 true
         */
        public boolean purgeSuspected() {
            return PurgeDetector.purgeSuspected(latestAudit.action(), businessAuditLog, auditLog, generationTask);
        }

        /**
         * 判定依据的一句话说明（页面与本接口都要能解释"凭什么报"）。
         *
         * @return 「分支A：…」/「分支B：…」/「无」
         */
        public String purgeEvidence() {
            return PurgeDetector.evidence(latestAudit.action(), businessAuditLog, auditLog, generationTask);
        }
    }

    /**
     * 取一次全库快照。
     *
     * @return 快照
     */
    public Snapshot snapshot() {
        AuditLog latest = auditLogRepository
                .findAllByOrderByCreatedAtDescIdDesc(PageRequest.of(0, 1))
                .getContent().stream().findFirst().orElse(null);
        AuditRef latestRef = latest == null
                ? AuditRef.NONE
                : new AuditRef(latest.getAction(), latest.getRequirementId(), latest.getCreatedAt());
        return new Snapshot(
                requirementRepository.count(),
                stageApprovalRepository.count(),
                auditLogRepository.count(),
                auditLogRepository.countByActionNot(PurgeDetector.DATA_PURGE_ACTION),
                auditLogRepository.countByAction(PurgeDetector.DATA_PURGE_ACTION),
                skillExecutionLogRepository.count(),
                generationTaskRepository.count(),
                codeGenTaskRepository.count(),
                stageBlockRecordRepository.count(),
                testReportIngestRepository.count(),
                latestRef);
    }

    /**
     * 组装 {@code /self-check} 的完整响应（T04）。
     *
     * <p><b>全库快照与窗口无关</b>：{@code tables} 永远返回；{@code windowScan} 只在调用方
     * 传了 {@code windowDays} 时才有值。这样运维不传参数也能一眼看到"库里有没有数据"，
     * 而想看"这次查询有多重"时再传窗口。</p>
     *
     * @param windowDays 可选窗口天数；null = 不返回窗口扫描块
     * @param now        截至时刻（注入而不是 {@code Instant.now()}，测试要能定死）
     * @return 自检响应
     */
    public SelfCheckVO selfCheck(Integer windowDays, Instant now) {
        Snapshot snapshot = snapshot();
        AuditLog newestBusiness = auditLogRepository
                .findTopByActionNotOrderByCreatedAtDescIdDesc(PurgeDetector.DATA_PURGE_ACTION)
                .orElse(null);

        Instant skillEarliest = skillExecutionLogRepository.findEarliestStartedAt();
        Instant skillLatest = skillExecutionLogRepository.findLatestStartedAt();
        Instant auditEarliest = auditLogRepository.findEarliestCreatedAt();
        Instant auditLatest = auditLogRepository.findLatestCreatedAt();

        SelfCheckVO.DataWindow dataWindow = new SelfCheckVO.DataWindow(
                skillEarliest, skillLatest, snapshot.skillExecutionLog(),
                auditEarliest, auditLatest, snapshot.auditLog(),
                "若最早记录的时间与你记忆中的首次使用相差整数小时（常见 8h），"
                        + "说明存储时区与页面时区不一致（jdbc.time_zone 未配，见交付说明 D-3）");

        WindowScanVO windowScan = null;
        if (windowDays != null) {
            InsightsWindow window = InsightsWindow.of(windowDays, now);
            // 与 summary 的 scanStats 是同一个 LoadedRows.scanStats 实现（不传任何筛选）
            windowScan = insightsRowLoader.load(window, now, null, null, null, null, null)
                    .scanStats(InsightsRowLoader.SLOW_WARNING_ROWS);
        }

        return new SelfCheckVO(now, InsightsWindow.INSIGHTS_ZONE.getId(),
                new SelfCheckVO.Tables(snapshot.requirement(), snapshot.stageApproval(), snapshot.auditLog(),
                        snapshot.businessAuditLog(), snapshot.dataPurgeAudit(), snapshot.skillExecutionLog(),
                        snapshot.generationTask(), snapshot.codeGenTask(), snapshot.stageBlockRecord(),
                        snapshot.testReportIngest()),
                new SelfCheckVO.LatestAudit(snapshot.latestAudit().action(),
                        snapshot.latestAudit().requirementId(), snapshot.latestAudit().createdAt()),
                snapshot.purgeSuspected(), snapshot.purgeEvidence(),
                newestBusiness == null ? null : newestBusiness.getCreatedAt(),
                dataWindow, healthWarnings(snapshot, skillLatest, now), windowScan);
    }

    /**
     * 结构化健康告警（排障用，不是业务指标）。
     *
     * @param snapshot    全库快照
     * @param skillLatest 最近一条 AI 留痕时间
     * @param now         截至时刻
     * @return 告警文案列表（无告警时为空列表）
     */
    private List<String> healthWarnings(Snapshot snapshot, Instant skillLatest, Instant now) {
        List<String> warnings = new ArrayList<>();
        if (snapshot.auditLog() == 0L) {
            warnings.add("audit_log 里一条记录都没有：阶段停留时长（M5）与卡点滞留（M10）都会是空的，"
                    + "这不是「没数据」，是「没有留痕」");
        } else if (snapshot.businessAuditLog() == 0L) {
            warnings.add("audit_log 只有清除动作（DATA_PURGE），没有任何业务审计："
                    + "历史趋势已不可恢复（见横幅 D 的判定依据）");
        }
        if (snapshot.skillExecutionLog() == 0L) {
            warnings.add("skill_execution_log 为空：三区（AI 执行）全部为空态");
        } else if (skillLatest == null || skillLatest.isBefore(now.minus(Duration.ofDays(7)))) {
            warnings.add("skill_execution_log 最近 7 天没有新记录：真实模型用量可能已停止上报");
        }
        if (snapshot.generationTask() == 0L) {
            warnings.add("generation_task 为空：若本库有真实需求，说明 AI 生成从未被触发过");
        }
        return List.copyOf(warnings);
    }
}
