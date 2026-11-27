package com.bank.aird.service.insights;

import com.bank.aird.config.InsightsConfig;
import com.bank.aird.entity.StageBlockRecord;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.StageBlockRecordRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import com.bank.aird.repository.insights.AiRow;
import com.bank.aird.repository.insights.ApprRow;
import com.bank.aird.repository.insights.AuditHopRow;
import com.bank.aird.repository.insights.ClaimRow;
import com.bank.aird.repository.insights.IngestRow;
import com.bank.aird.repository.insights.ReqRow;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 看板取数层：<b>6 条投影查询 + 5 个内存筛选</b>，一次请求只查一次。
 *
 * <p><b>为什么筛选在内存里做</b>（设计 §1.3）：PRD 有 5 个筛选（计划 / 8 阶段 / 11 Skill 阶段 /
 * 模型 / 模式）。全下推 SQL 会得到 2⁴ 个 {@code @Query} 组合；而
 * {@code :param is null or ...} 的写法在本仓已被记为运行时 500 风险
 * （{@code SkillExecutionLogRepository} 类内注释有实测记录）。所以：</p>
 * <ul>
 *   <li><b>正确性</b>与下推 SQL 完全等价（过滤后的集合相同）；</li>
 *   <li><b>代价</b>是筛选不减少扫描量，只减少展示量。成本上界由「窗口 ≤ 90 天 + 只投影标量列」保证；</li>
 *   <li><b>升级触发点</b>：{@link LoadedRows#scanStats} 把扫描行数暴露到页面上，
 *       任一类超过 20 万行就必须改成 SQL 聚合或加日汇总表（本轮不做，设计 §9.2 R5 的分水岭）。</li>
 * </ul>
 *
 * <p><b>为什么需求查询的窗口下界取 {@code prevFromInclusive} 而不是本期起点</b>：
 * 一区要算"较上期 +N"，上期也要有需求行。而 Q-REQ 的谓词是
 * {@code archived = false OR createdAt >= :from}——若下界取本期起点，
 * 「上期创建、现已归档」的需求会被漏掉，M1 的上期值就偏低，
 * 环比方向可能整个反过来。</p>
 *
 * <p><b>本类不写库</b>：全部是 find 类调用，没有 save / update / delete。</p>
 */
@Component
public class InsightsRowLoader {

    private final RequirementRepository requirementRepository;
    private final StageApprovalRepository stageApprovalRepository;
    private final AuditLogRepository auditLogRepository;
    private final SkillExecutionLogRepository skillExecutionLogRepository;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final TestReportIngestRepository testReportIngestRepository;
    private final StageBlockRecordRepository stageBlockRecordRepository;
    private final InsightsConfig insightsConfig;

    /**
     * @param requirementRepository       Q-REQ
     * @param stageApprovalRepository     Q-APPR-WIN / Q-APPR-REJ
     * @param auditLogRepository          Q-AUDIT
     * @param skillExecutionLogRepository Q-AI
     * @param codeGenTaskRepository       Q-CLAIM
     * @param testReportIngestRepository  Q-INGEST（M9 / P2）
     * @param stageBlockRecordRepository  M8 / P3（复用既有 findByActionIsNull…）
     * @param insightsConfig              阈值与回溯天数
     */
    public InsightsRowLoader(RequirementRepository requirementRepository,
                             StageApprovalRepository stageApprovalRepository,
                             AuditLogRepository auditLogRepository,
                             SkillExecutionLogRepository skillExecutionLogRepository,
                             CodeGenTaskRepository codeGenTaskRepository,
                             TestReportIngestRepository testReportIngestRepository,
                             StageBlockRecordRepository stageBlockRecordRepository,
                             InsightsConfig insightsConfig) {
        this.requirementRepository = requirementRepository;
        this.stageApprovalRepository = stageApprovalRepository;
        this.auditLogRepository = auditLogRepository;
        this.skillExecutionLogRepository = skillExecutionLogRepository;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.testReportIngestRepository = testReportIngestRepository;
        this.stageBlockRecordRepository = stageBlockRecordRepository;
        this.insightsConfig = insightsConfig;
    }

    /** 4 个卡点阶段（①③④⑧）—— 一次通过率只在这 4 个阶段有意义。 */
    public static final List<String> FOUR_GATE_STAGES = List.of(
            "REQUIREMENT_REVIEW", "SPEC_REVIEW", "FEATURE_STORY", "TEST_REPORT");

    /** 三区 ai_mode 归一值（null → UNKNOWN）。 */
    public static final String MODE_REAL = "REAL";
    /** 三区 ai_mode 归一值。 */
    public static final String MODE_MOCK = "MOCK";
    /** 三区 ai_mode 归一值：库里 ai_mode 为空的行走这一档。 */
    public static final String MODE_UNKNOWN = "UNKNOWN";

    /**
     * 扫描行数的慢查询阈值（设计 §9.2 R5 的分水岭：任一类超过就说明"内存筛选"这套策略到头了，
     * 必须改 SQL 聚合或加日汇总表）。
     *
     * <p>放在本类是因为<b>数行数的人在这里</b>；summary 与 self-check 都引用这一个常量，
     * 避免"两个页面各自判断数据量大"的经典分叉。</p>
     */
    public static final long SLOW_WARNING_ROWS = 200_000L;

    /**
     * 一次请求取到的全部行（已按 5 个筛选过）。
     *
     * @param window              时间窗
     * @param asOf                截至时刻（四区共用）
     * @param planId              计划筛选（null = 不筛）
     * @param stage               8 阶段筛选（null = 不筛；<b>只影响二区</b>）
     * @param skillStage          11 Skill 阶段筛选（null = 不筛；<b>只影响三区</b>）
     * @param model               模型筛选（null = 不筛；只影响三区）
     * @param aiMode              模式筛选（null = 不筛；只影响三区）
     * @param reqRows             需求投影（在办 + 两个窗口内新建）
     * @param reqById             需求 ID → 投影
     * @param planReqIds          计划内的需求 ID 集合；null = 未按计划筛（此时**不得**用它去过滤三区/四区）
     * @param apprWindowRows      本期留痕
     * @param apprPrevRows        上期留痕（只为 M7 的 previousTotal 与环比）
     * @param rejectRows          历史上（下界不限）4 个卡点阶段的打回
     * @param auditHops           阶段流转（含 dwell 回溯段）
     * @param hopsByReq           需求 ID → 流转行（按 createdAt 升序）
     * @param aiRows              本期 AI 调用
     * @param aiPrevRows          上期 AI 调用
     * @param claimRows           认领任务
     * @param reportCandidates    M9 候选需求（状态 ∈ ⑥⑦⑧/已完成，已按计划与阶段筛过）
     * @param ingestRows          候选需求的报告回执
     * @param waitingRequirements M10 候选需求（当前处于人工确认卡点）
     * @param openBlocks          未处置阻断（M8 快照）
     */
    public record LoadedRows(
            InsightsWindow window,
            Instant asOf,
            Long planId,
            String stage,
            String skillStage,
            String model,
            String aiMode,
            List<ReqRow> reqRows,
            Map<Long, ReqRow> reqById,
            Set<Long> planReqIds,
            List<ApprRow> apprWindowRows,
            List<ApprRow> apprPrevRows,
            List<ApprRow> rejectRows,
            List<AuditHopRow> auditHops,
            Map<Long, List<AuditHopRow>> hopsByReq,
            List<AiRow> aiRows,
            List<AiRow> aiPrevRows,
            List<ClaimRow> claimRows,
            List<ReqRow> reportCandidates,
            List<IngestRow> ingestRows,
            List<ReqRow> waitingRequirements,
            List<StageBlockRecord> openBlocks) {

        /**
         * 本次请求实际扫描了多少行（6 项）。
         *
         * <p>成本为 0：每个数就是已经拿到的那个 {@code List} 的 {@code size()}。
         * 之所以要暴露它，是因为"筛选在内存里做"的代价必须可见（见类注释）。</p>
         *
         * @param slowThreshold 单项超阈值的行数（设计定 20 万）
         * @return 扫描统计（含 slowWarning 文案）
         */
        public com.bank.aird.dto.insights.WindowScanVO scanStats(long slowThreshold) {
            String warnTable = null;
            long warnRows = 0L;
            if (aiRows.size() > slowThreshold) {
                warnTable = "skill_execution_log";
                warnRows = aiRows.size();
            } else if (auditHops.size() > slowThreshold) {
                warnTable = "audit_log";
                warnRows = auditHops.size();
            } else if (approvalRowsCount() > slowThreshold) {
                warnTable = "stage_approval";
                warnRows = approvalRowsCount();
            } else if (claimRows.size() > slowThreshold) {
                warnTable = "code_gen_task";
                warnRows = claimRows.size();
            } else if (reqRows.size() > slowThreshold) {
                warnTable = "requirement";
                warnRows = reqRows.size();
            } else if (ingestRows.size() > slowThreshold) {
                warnTable = "test_report_ingest";
                warnRows = ingestRows.size();
            }
            boolean slow = warnTable != null;
            String text = slow
                    ? "数据量大（" + warnTable + " 近 " + window.windowDays() + " 天 "
                    + oneDecimal(warnRows / 10_000.0) + " 万行），本页查询可能变慢；建议缩短时间范围。"
                    : null;
            return new com.bank.aird.dto.insights.WindowScanVO(
                    window.windowDays(), window.fromInclusive(), window.toExclusive(),
                    aiRows.size(), approvalRowsCount(), auditHops.size(), claimRows.size(),
                    reqRows.size(), ingestRows.size(), slow, text);
        }

        private long approvalRowsCount() {
            return apprWindowRows.size();
        }

        /** 行数 → 万行，保留 1 位小数（文案里用）。 */
        private static String oneDecimal(double value) {
            return InsightsBucketer.oneDecimal(value);
        }
    }

    /**
     * 取数主入口。
     *
     * @param window     时间窗
     * @param asOf       截至时刻（由调用方给一次，四区共用，避免跨零点自相矛盾）
     * @param planId     计划筛选
     * @param stage      8 阶段筛选（只影响二区）
     * @param skillStage 11 Skill 阶段筛选（只影响三区）
     * @param model      模型筛选（只影响三区）
     * @param aiMode     模式筛选（只影响三区）
     * @return 已筛选的行集合
     */
    public LoadedRows load(InsightsWindow window,
                           Instant asOf,
                           Long planId,
                           String stage,
                           String skillStage,
                           String model,
                           String aiMode) {
        // ① 需求：下界取上期起点，这样"上期新建、现已归档"的需求也在集合里
        List<ReqRow> reqAll = requirementRepository.findInsightsRows(window.prevFromInclusive());
        List<ReqRow> reqFiltered = reqAll.stream()
                .filter(r -> planId == null || planId.equals(r.planId()))
                .toList();
        Map<Long, ReqRow> reqById = new LinkedHashMap<>();
        for (ReqRow row : reqFiltered) {
            if (row.id() != null) {
                reqById.put(row.id(), row);
            }
        }
        Set<Long> planReqIds = planId == null ? null : new LinkedHashSet<>(reqById.keySet());

        // ② 留痕：本期 + 上期 + 历史打回
        List<ApprRow> apprWindow = filterByReqIds(
                stageApprovalRepository.findWindowRows(window.fromInclusive(), window.toExclusive()),
                planReqIds);
        List<ApprRow> apprPrev = filterByReqIds(
                stageApprovalRepository.findWindowRows(window.prevFromInclusive(), window.prevToExclusive()),
                planReqIds);
        List<ApprRow> rejects = filterByReqIds(
                stageApprovalRepository.findRejectRows(StageAction.REJECT, FOUR_GATE_STAGES,
                        window.toExclusive()),
                planReqIds);

        // ③ 阶段流转：下界按 dwell-lookback-days 往前推
        Instant lookbackFrom = window.fromMinusDays(insightsConfig.getDwellLookbackDays());
        List<AuditHopRow> hops = auditLogRepository.findHops(lookbackFrom, window.toExclusive());
        if (planReqIds != null) {
            hops = hops.stream().filter(h -> planReqIds.contains(h.requirementId())).toList();
        }
        Map<Long, List<AuditHopRow>> hopsByReq = new LinkedHashMap<>();
        for (AuditHopRow hop : hops) {
            hopsByReq.computeIfAbsent(hop.requirementId(), k -> new ArrayList<>()).add(hop);
        }
        for (List<AuditHopRow> list : hopsByReq.values()) {
            list.sort(Comparator.comparing(AuditHopRow::createdAt,
                    Comparator.nullsLast(Comparator.naturalOrder())));
        }

        // ④ AI 调用：本期 + 上期，套三区三个筛选
        List<AiRow> aiWindow = filterAiRows(
                skillExecutionLogRepository.findWindowRows(window.fromInclusive(), window.toExclusive()),
                planReqIds, skillStage, model, aiMode);
        List<AiRow> aiPrev = filterAiRows(
                skillExecutionLogRepository.findWindowRows(window.prevFromInclusive(),
                        window.prevToExclusive()),
                planReqIds, skillStage, model, aiMode);

        // ⑤ 认领任务（快照，不按窗口筛）
        List<ClaimRow> claims = filterClaimRows(codeGenTaskRepository.findClaimRows(), planReqIds);

        // ⑥ 二区候选：M9（报告缺失）与 M10（卡点滞留），阶段筛选在此生效
        List<ReqRow> reportCandidates = reqFiltered.stream()
                .filter(r -> r.status() != null && InsightsRows.REPORT_CANDIDATE_STATUSES.contains(r.status()))
                .filter(r -> matchesStage(r.status(), stage))
                .toList();
        List<ReqRow> waiting = reqFiltered.stream()
                .filter(r -> r.status() != null && r.status().isWaitingConfirm())
                .filter(r -> matchesStage(r.status(), stage))
                .toList();

        // ⑦ 报告回执：只在有候选时发查询（in () 在部分库上是语法错）
        List<Long> candidateIds = reportCandidates.stream().map(ReqRow::id).filter(Objects::nonNull).toList();
        List<IngestRow> ingests = candidateIds.isEmpty()
                ? List.of()
                : testReportIngestRepository.findInsightsRows(candidateIds);

        // ⑧ 未处置阻断（M8 快照；未处置恒为个位数，复用既有派生查询即可）
        List<StageBlockRecord> openBlocks = stageBlockRecordRepository.findByActionIsNullOrderByCreatedAtDesc();

        return new LoadedRows(window, asOf, planId, stage, skillStage, model, aiMode,
                reqFiltered, reqById, planReqIds,
                apprWindow, apprPrev, rejects, hops, hopsByReq,
                aiWindow, aiPrev, claims, reportCandidates, ingests, waiting, openBlocks);
    }

    /**
     * 按计划内的需求 ID 过滤留痕行。
     *
     * @param rows       留痕行
     * @param planReqIds 计划内需求 ID；<b>null 表示未按计划筛，一律保留</b>
     * @return 过滤后的行
     */
    private List<ApprRow> filterByReqIds(List<ApprRow> rows, Set<Long> planReqIds) {
        if (planReqIds == null) {
            return rows;
        }
        return rows.stream().filter(r -> planReqIds.contains(r.requirementId())).toList();
    }

    /**
     * 三区筛选（计划 / Skill 阶段 / 模型 / 模式）。
     *
     * @param rows       调用行
     * @param planReqIds 计划内需求 ID；null = 不筛
     * @param skillStage Skill 阶段名；null = 不筛
     * @param model      模型名；null = 不筛
     * @param aiMode     模式（REAL/MOCK/UNKNOWN）；null = 不筛
     * @return 过滤后的行
     */
    private List<AiRow> filterAiRows(List<AiRow> rows, Set<Long> planReqIds,
                                     String skillStage, String model, String aiMode) {
        List<AiRow> out = rows;
        if (planReqIds != null) {
            out = out.stream().filter(r -> planReqIds.contains(r.requirementId())).toList();
        }
        if (skillStage != null) {
            out = out.stream().filter(r -> skillStage.equals(r.stage())).toList();
        }
        if (model != null) {
            out = out.stream().filter(r -> model.equals(r.modelName())).toList();
        }
        if (aiMode != null) {
            out = out.stream().filter(r -> aiMode.equals(modeOf(r.aiMode()))).toList();
        }
        return out;
    }

    /**
     * 认领行按计划过滤。
     *
     * @param rows       认领行
     * @param planReqIds 计划内需求 ID；null = 不筛
     * @return 过滤后的行
     */
    private List<ClaimRow> filterClaimRows(List<ClaimRow> rows, Set<Long> planReqIds) {
        if (planReqIds == null) {
            return rows;
        }
        return rows.stream().filter(r -> planReqIds.contains(r.requirementId())).toList();
    }

    /**
     * 需求状态是否属于某个 8 阶段。
     *
     * @param status     需求状态
     * @param stageName  8 阶段名；null = 不筛（一律匹配）
     * @return 匹配为 true
     */
    private boolean matchesStage(RequirementStatus status, String stageName) {
        if (stageName == null) {
            return true;
        }
        return status.getStage() != null && stageName.equals(status.getStage().name());
    }

    /**
     * {@code ai_mode} 归一：库里为 null 的行走 UNKNOWN。
     *
     * <p><b>为什么不直接把 null 当成 REAL</b>：{@code AiRunRecorder.java:222} 在失败路径
     * 硬编码了 REAL（既有缺陷 D-1），所以库里的 null 只代表"早期/未记录"，
     * 归到 REAL 会把未知算成真实调用，进一步放大那个偏差。</p>
     *
     * @param aiMode 库值
     * @return REAL / MOCK / UNKNOWN
     */
    public static String modeOf(String aiMode) {
        if (aiMode == null || aiMode.isBlank()) {
            return MODE_UNKNOWN;
        }
        return aiMode;
    }
}
