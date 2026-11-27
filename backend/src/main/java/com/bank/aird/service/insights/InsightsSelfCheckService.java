package com.bank.aird.service.insights;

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

import java.time.Instant;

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

    /**
     * @param requirementRepository       需求表计数
     * @param stageApprovalRepository     审批表计数
     * @param auditLogRepository          审计计数 + 最新一条
     * @param skillExecutionLogRepository AI 留痕计数
     * @param generationTaskRepository    生成任务计数（分支 B 的锚）
     * @param codeGenTaskRepository       编码任务计数（场景 B 的空库判定）
     * @param stageBlockRecordRepository  阻断记录计数
     * @param testReportIngestRepository  报告回执计数
     */
    public InsightsSelfCheckService(RequirementRepository requirementRepository,
                                    StageApprovalRepository stageApprovalRepository,
                                    AuditLogRepository auditLogRepository,
                                    SkillExecutionLogRepository skillExecutionLogRepository,
                                    GenerationTaskRepository generationTaskRepository,
                                    CodeGenTaskRepository codeGenTaskRepository,
                                    StageBlockRecordRepository stageBlockRecordRepository,
                                    TestReportIngestRepository testReportIngestRepository) {
        this.requirementRepository = requirementRepository;
        this.stageApprovalRepository = stageApprovalRepository;
        this.auditLogRepository = auditLogRepository;
        this.skillExecutionLogRepository = skillExecutionLogRepository;
        this.generationTaskRepository = generationTaskRepository;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.stageBlockRecordRepository = stageBlockRecordRepository;
        this.testReportIngestRepository = testReportIngestRepository;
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
}
