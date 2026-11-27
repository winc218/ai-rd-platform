package com.bank.aird.service.insights;

import com.bank.aird.config.InsightsConfig;
import com.bank.aird.dto.insights.AiExecutionVO;
import com.bank.aird.dto.insights.BannersVO;
import com.bank.aird.dto.insights.ClaimDeliveryVO;
import com.bank.aird.dto.insights.CountCardVO;
import com.bank.aird.dto.insights.DwellRowVO;
import com.bank.aird.dto.insights.FirstPassRowVO;
import com.bank.aird.dto.insights.InsightsFilterVO;
import com.bank.aird.dto.insights.InsightsSummaryVO;
import com.bank.aird.dto.insights.InsightsWindowVO;
import com.bank.aird.dto.insights.MetricMetaVO;
import com.bank.aird.dto.insights.NumberCardVO;
import com.bank.aird.dto.insights.StageQualityVO;
import com.bank.aird.dto.insights.ThroughputVO;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.RequirementPlanRepository;
import com.bank.aird.repository.insights.AiRow;
import com.bank.aird.repository.insights.ApprRow;
import com.bank.aird.repository.insights.ClaimRow;
import com.bank.aird.repository.insights.ReqRow;
import com.bank.aird.ai.AiRunRecorder;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 四区统计组装（{@code GET /insights/summary}）。
 *
 * <p><b>本轮铁律：本类不写库。</b>全部方法只读 {@link InsightsRowLoader.LoadedRows} 与全库快照，
 * 没有 save / update / delete / 通知。任何一个写操作进来都是设计走偏（PRD N4）。</p>
 *
 * <p><b>与 {@code GET /ai/executions/cost} 的关系</b>：三区的字段名与口径与
 * {@code AiRunQueryService.costByStage} 对齐（{@code calls} / {@code promptTokens} /
 * {@code completionTokens} / {@code totalTokens}），但<b>查询形态完全不同</b>：
 * 那边是"按单个 {@code requirementId} 全量装载 → 内存累加"，服务需求详情页；
 * 这边是"全局 + 时间窗 + 只投影标量列"。<b>禁止把两者合并</b>——
 * 合并后必有一侧被迫全量装载（设计 §1.4）。</p>
 *
 * <p><b>空态纪律（本类最重要的约束）</b>：任何聚合方法都必须能接收<b>零行输入</b>并正常返回，
 * 此时卡片 {@code value=null} 且 {@code emptyText} 非空，<b>绝不出现 0 / 0.0 / NaN</b>。
 * 哪个方法要求"至少一行"就说明它把"没有数据"当异常，产品上就是错的（设计 §7 T03 判据 4）。</p>
 */
@Service
public class InsightsSummaryService {

    /** 扫描行数的慢查询阈值（设计 §9.2 R5 的分水岭：超过就必须改 SQL 聚合）。 */
    private static final long SLOW_WARNING_ROWS = 200_000L;

    /** {@code AiRunRecorder} 的 5 个执行状态常量，直接复用而不是重写字面量。 */
    private static final String ST_SUCCESS = AiRunRecorder.STATUS_SUCCESS;
    private static final String ST_DEGRADED = AiRunRecorder.STATUS_DEGRADED;
    private static final String ST_VALIDATION_FAILED = AiRunRecorder.STATUS_HUMAN_CONFIRM;
    private static final String ST_FAILED = AiRunRecorder.STATUS_FAILED;

    /** M17 的固定原因（PRD §3.3 原文口径）。 */
    private static final String COST_REASON =
            "本版不提供：model_config 无单价字段（V1:298-310），全仓无计价配置。"
                    + "要做得先加计价配置，属新增写入路径 + 新迁移，超出本轮只读范围。";
    /** M20 的固定原因（PRD §3.3 原文口径）。 */
    private static final String MERGE_REASON =
            "本版不提供：code_gen_task 无 merged_at 列（V11:196-228），平台不追踪 merge 结果"
                    + "（不代 push、不合并），无法给出到合并耗时。";

    private final InsightsRowLoader rowLoader;
    private final InsightsSelfCheckService selfCheckService;
    private final RequirementPlanRepository requirementPlanRepository;
    private final InsightsConfig insightsConfig;

    /**
     * @param rowLoader                 取数层
     * @param selfCheckService          全库快照（banners 用，与 /self-check 同一实现）
     * @param requirementPlanRepository 计划名称（筛选下拉用；计划表极小，不计入 scanStats）
     * @param insightsConfig            回溯天数、阶段滞留阈值
     */
    public InsightsSummaryService(InsightsRowLoader rowLoader,
                                  InsightsSelfCheckService selfCheckService,
                                  RequirementPlanRepository requirementPlanRepository,
                                  InsightsConfig insightsConfig) {
        this.rowLoader = rowLoader;
        this.selfCheckService = selfCheckService;
        this.requirementPlanRepository = requirementPlanRepository;
        this.insightsConfig = insightsConfig;
    }

    /**
     * 组装四区统计。
     *
     * @param windowDays 窗口天数（已由控制器校验为 7/30/90）
     * @param now        当前时刻（注入而不是内部 {@code Instant.now()}：测试要能定死"今天"）
     * @param planId     计划筛选
     * @param stage      8 阶段筛选（只影响二区）
     * @param skillStage 11 Skill 阶段筛选（只影响三区）
     * @param model      模型筛选（只影响三区）
     * @param aiMode     模式筛选（只影响三区）
     * @return 四区统计
     */
    public InsightsSummaryVO summary(int windowDays, Instant now, Long planId,
                                     String stage, String skillStage, String model, String aiMode) {
        InsightsWindow window = InsightsWindow.of(windowDays, now);
        // asOf 只取一次，四区共用（PRD §4.6：页面写"数据截至 X"必须是一个时刻）
        Instant asOf = now;
        InsightsRowLoader.LoadedRows rows = rowLoader.load(window, asOf, planId, stage, skillStage, model, aiMode);
        InsightsSelfCheckService.Snapshot snapshot = selfCheckService.snapshot();

        ThroughputVO throughput = throughput(rows);
        StageQualityVO quality = stageQuality(rows);
        AiExecutionVO ai = aiExecution(rows);
        ClaimDeliveryVO claim = claimDelivery(rows);

        BannersVO banners = new BannersVO(
                snapshot.emptyDatabase(),
                snapshot.purgeSuspected(),
                new BannersVO.PurgeCountsVO(snapshot.requirement(), snapshot.stageApproval(), snapshot.auditLog()),
                snapshot.latestAudit().createdAt() != null
                        && PurgeDetector.DATA_PURGE_ACTION.equals(snapshot.latestAudit().action())
                        ? snapshot.latestAudit().createdAt() : null);

        return new InsightsSummaryVO(asOf, InsightsWindowVO.of(window), filters(rows), throughput,
                quality, ai, claim, rows.scanStats(SLOW_WARNING_ROWS), banners);
    }

    // ==================== 一区：需求吞吐（M1–M4） ====================

    /**
     * 一区：新建 / 完成 / 在办存量 / 平均交付周期。
     *
     * @param rows 已筛选的行
     * @return 一区 VO
     */
    private ThroughputVO throughput(InsightsRowLoader.LoadedRows rows) {
        InsightsWindow window = rows.window();
        int n = window.windowDays();

        // M1 新建：窗口内创建的需求数
        long created = rows.reqRows().stream()
                .filter(r -> inRange(r.createdAt(), window.fromInclusive(), window.toExclusive()))
                .count();
        long createdPrev = rows.reqRows().stream()
                .filter(r -> inRange(r.createdAt(), window.prevFromInclusive(), window.prevToExclusive()))
                .count();
        Long createdValue = created == 0L ? null : created;
        CountCardVO createdCard = new CountCardVO(
                createdValue,
                createdPrev == 0L ? null : createdPrev,
                createdValue == null ? null : InsightsBucketer.deltaText(created, createdPrev),
                "近 " + n + " 天无新建需求",
                MetricMetaVO.precise("本期创建的需求数（按 requirement.created_at 落在窗口内计数）",
                        "requirement", "id, created_at, plan_id"));

        // M2 完成：窗口内 TEST_REPORT 的 APPROVE，按需求去重（同一需求回滚重走 ⑧ 会多次 APPROVE）
        Map<Long, ApprRow> completedByReq = InsightsBucketer.earliestByRequirement(
                rows.apprWindowRows().stream()
                        .filter(r -> "TEST_REPORT".equals(r.stage()) && r.action() == StageAction.APPROVE)
                        .toList());
        long completed = completedByReq.size();
        long completedPrev = InsightsBucketer.earliestByRequirement(
                rows.apprPrevRows().stream()
                        .filter(r -> "TEST_REPORT".equals(r.stage()) && r.action() == StageAction.APPROVE)
                        .toList()).size();
        Long completedValue = completed == 0L ? null : completed;
        CountCardVO completedCard = new CountCardVO(
                completedValue,
                completedPrev == 0L ? null : completedPrev,
                completedValue == null ? null : InsightsBucketer.deltaText(completed, completedPrev),
                "近 " + n + " 天无完成需求",
                MetricMetaVO.precise(
                        "本期在⑧测试报告阶段被确认通过的需求数（同一需求多次 APPROVE 只算一次）",
                        "stage_approval", "requirement_id, stage, action, operate_time"));

        // M3 在办存量：快照，不受窗口影响，无环比
        long inProgress = rows.reqRows().stream()
                .filter(r -> Boolean.FALSE.equals(r.archived()))
                .filter(r -> r.status() != null && !r.status().isTerminal())
                .count();
        CountCardVO inProgressCard = new CountCardVO(
                inProgress == 0L ? null : inProgress,
                null,
                null,
                "当前无在办需求",
                MetricMetaVO.precise("当前未归档且未到终态（已完成/已终止）的需求数（快照，不受时间窗影响）",
                        "requirement", "status, archived"));

        // M4 平均交付周期：只统计窗口内完成的需求 → 幸存者偏差（偏短）
        List<Double> cycles = new ArrayList<>();
        for (Map.Entry<Long, ApprRow> entry : completedByReq.entrySet()) {
            ReqRow req = rows.reqById().get(entry.getKey());
            if (req == null || req.createdAt() == null || entry.getValue().operateTime() == null) {
                // 需求已被清（Q-REQ 取不到）→ 跳过并计入 skipped，不猜
                continue;
            }
            Duration duration = Duration.between(req.createdAt(), entry.getValue().operateTime());
            double days = duration.toSeconds() / 86_400.0;
            if (days < 0) {
                // 完成早于创建 = 数据异常，跳过而不是把它算成 0 天拉低均值
                continue;
            }
            cycles.add(days);
        }
        Double avgCycle = InsightsBucketer.mean(cycles);
        NumberCardVO avgCycleCard = new NumberCardVO(
                avgCycle,
                (long) cycles.size(),
                null,
                null,
                "近 " + n + " 天无完成需求，无法计算",
                MetricMetaVO.biased(
                        "窗口内完成的需求，其 created_at 到⑧确认时刻的平均天数（分母 = 参与计算的需求数）",
                        "requirement, stage_approval", "requirement.created_at, stage_approval.operate_time",
                        "偏短",
                        "幸存者偏差：只统计窗口内已完成的需求，仍在跑的长尾不进分母；"
                                + "需求已被清除的也跳过"));

        return new ThroughputVO(createdCard, completedCard, inProgressCard, avgCycleCard);
    }

    // ==================== 二区：卡点与质量（M5–M10） ====================

    /**
     * 二区：一次通过率 / 停留 Top3 / 打回升级 / 阻断 / 报告缺失 / 卡点滞留。
     *
     * @param rows 已筛选的行
     * @return 二区 VO
     */
    private StageQualityVO stageQuality(InsightsRowLoader.LoadedRows rows) {
        InsightsWindow window = rows.window();
        String stageFilter = rows.stage();

        // M6 一次通过率（固定 4 行，①③④⑧）
        MetricMetaVO firstPassMeta = new MetricMetaVO(MetricMetaVO.BIASED,
                "该阶段本期被确认的需求中，此前从未被打回过的比例（分母 = 本期确认的需求数，不是确认动作数）",
                "stage_approval", "requirement_id, stage, action, operate_time",
                "偏差",
                "① 只统计 ①③④⑧ 四个卡点，⑤⑥⑦ 无人工确认不进分母；"
                        + "② 同毫秒多条确认用雪花 id 兜底；③ 历史 REJECT 的 reject_seq 为空但 action 仍可判，不影响");
        List<FirstPassRowVO> firstPassRows = new ArrayList<>();
        for (MergedStageEnum stageEnum : MergedStageEnum.values()) {
            if (!stageEnum.isConfirmGate()) {
                continue;
            }
            String stageName = stageEnum.name();
            if (stageFilter != null && !stageFilter.equals(stageName)) {
                // 阶段筛选只保留那一行，其余行给空态（不隐藏行，否则读者以为阶段少了一个）
                firstPassRows.add(new FirstPassRowVO(stageName, stageEnum.getLabel(), stageEnum.getOrder(),
                        null, 0L, 0L, "已按阶段筛选，本行未参与统计", firstPassMeta));
                continue;
            }
            Map<Long, ApprRow> approves = InsightsBucketer.earliestByRequirement(
                    rows.apprWindowRows().stream()
                            .filter(r -> stageName.equals(r.stage()) && r.action() == StageAction.APPROVE)
                            .toList());
            long pairs = approves.size();
            long firstPass = approves.values().stream()
                    .filter(a -> !hasRejectBefore(rows.rejectRows(), a))
                    .count();
            firstPassRows.add(new FirstPassRowVO(stageName, stageEnum.getLabel(), stageEnum.getOrder(),
                    InsightsBucketer.firstPassRate(firstPass, pairs), firstPass, pairs,
                    "本期无确认记录", firstPassMeta));
        }

        // M5 阶段停留 Top3
        Instant lookbackFrom = window.fromMinusDays(insightsConfig.getDwellLookbackDays());
        InsightsRows.Dwell dwell = InsightsRows.dwell(rows.hopsByReq(), rows.reqById(), window,
                rows.asOf(), lookbackFrom);
        List<DwellRowVO> dwellTop = InsightsBucketer.dwellTop(dwell.segments(), 3).stream()
                .map(stat -> {
                    MergedStageEnum stageEnum = MergedStageEnum.valueOf(stat.stage());
                    return new DwellRowVO(stat.stage(), stageEnum.getLabel(), stageEnum.getOrder(),
                            stat.avgDays(), stat.sampleSize(), stat.openSegments());
                })
                .toList();
        long openSegments = dwell.segments().stream().filter(InsightsBucketer.DwellSegment::open).count();
        String dwellNote = "含 " + openSegments + " 条仍在停留中的段（按截至时刻计）；另有 "
                + dwell.overLong() + " 条超 " + insightsConfig.getDwellLookbackDays()
                + " 天未流转未计入";

        // M7 打回升级
        List<ApprRow> escalated = rows.apprWindowRows().stream()
                .filter(r -> r.escalationLevel() == com.bank.aird.enums.EscalationLevel.FORCED_MANUAL)
                .toList();
        long escalationTotal = escalated.size();
        long unresponded = escalated.stream().filter(r -> r.respondedAt() == null).count();
        long escalatedPrev = rows.apprPrevRows().stream()
                .filter(r -> r.escalationLevel() == com.bank.aird.enums.EscalationLevel.FORCED_MANUAL)
                .count();
        StageQualityVO.EscalationVO escalation = new StageQualityVO.EscalationVO(
                escalationTotal == 0L ? null : escalationTotal,
                unresponded,
                escalatedPrev == 0L ? null : escalatedPrev,
                escalationTotal == 0L ? null : InsightsBucketer.deltaText(escalationTotal, escalatedPrev),
                "本期无打回升级",
                MetricMetaVO.precise("本期连续打回达上限（escalation_level=FORCED_MANUAL）的留痕数，"
                                + "其中 responded_at 为空即尚未人工响应",
                        "stage_approval", "escalation_level, responded_at, operate_time"));

        // M8 阻断未处置（快照）
        long openBlocks = rows.openBlocks().stream()
                .filter(b -> rows.planReqIds() == null || rows.planReqIds().contains(b.getRequirementId()))
                .count();
        StageQualityVO.BlocksVO blocks = new StageQualityVO.BlocksVO(
                openBlocks == 0L ? null : openBlocks,
                "当前无未处置阻断",
                MetricMetaVO.precise("当前 action 为空（尚未人工放行/重试/终止）的阻断记录数（快照）",
                        "stage_block_record", "action, created_at"));

        // M9 报告缺失（与巡检 P2 同一实现）
        InsightsRows.ReportGap gap = InsightsRows.reportGap(rows.reportCandidates(), rows.ingestRows());
        StageQualityVO.ReportMissingVO reportMissing = new StageQualityVO.ReportMissingVO(
                gap.isEmpty() ? null : gap.total(),
                gap.isEmpty() ? null : gap.noReport(),
                gap.isEmpty() ? null : gap.notVerified(),
                // previousTotal 恒 null：需求状态是快照，我们没有"上期某需求处于哪个阶段"的历史，
                // 编一个上期值出来就是假环比。字段保留是为了以后有状态变更历史时能填。
                null,
                null,
                "所有在途需求报告齐备",
                MetricMetaVO.biased("处于 ⑥⑦⑧ 与已完成的需求中，没有一份"
                                + "「receipt_state ∈ {PASS, FAIL} 且 ownership=VERIFIED」的可绑定报告的需求数"
                                + "（分母 = 这些状态的需求总数）",
                        "requirement, test_report_ingest", "requirement.status, test_report_ingest.receipt_state, ownership",
                        "偏高",
                        "「缺失」≠「没通过」：报告成立但用例失败（receipt_state=FAIL）算齐备；"
                                + "归属不符/无法校验（ownership≠VERIFIED）算缺失。两个子计数口径不同，不得压成一个数"));

        // M10 卡点滞留
        InsightsRows.StalledGates stalled = InsightsRows.stalledGates(rows.waitingRequirements(),
                rows.hopsByReq(), rows.asOf(), insightsConfig.getStallDays(),
                insightsConfig.getStallLookbackDays());
        StageQualityVO.StalledGatesVO stalledVO = new StageQualityVO.StalledGatesVO(
                stalled.items(),
                stalled.undecidable(),
                MetricMetaVO.biased("当前处于人工确认卡点、且已等待超过阈值天数的需求（阈值见巡检的判定口径行）",
                        "requirement, audit_log", "requirement.status, audit_log.stage_to, audit_log.created_at",
                        "偏短",
                        "进入时刻取自 audit_log 中最近一条 stage_to=当前状态 的记录；"
                                + "早于可查范围（默认 " + insightsConfig.getStallLookbackDays()
                                + " 天）的按下界处理并标 approximate"));

        return new StageQualityVO(StageQualityVO.DIMENSION_LABEL, firstPassRows, dwellTop, dwellNote,
                escalation, blocks, reportMissing, stalledVO);
    }

    /**
     * 该确认之前是否存在同需求同阶段的打回。
     *
     * @param rejectRows 历史打回行（下界不限，已按计划筛过）
     * @param approve    一条确认
     * @return 有打回 → true（该确认不算一次通过）
     */
    private boolean hasRejectBefore(List<ApprRow> rejectRows, ApprRow approve) {
        if (rejectRows == null || approve == null || approve.operateTime() == null) {
            return false;
        }
        for (ApprRow reject : rejectRows) {
            if (!approve.requirementId().equals(reject.requirementId())) {
                continue;
            }
            if (!approve.stage().equals(reject.stage())) {
                continue;
            }
            if (reject.operateTime() != null && reject.operateTime().isBefore(approve.operateTime())) {
                return true;
            }
        }
        return false;
    }

    // ==================== 三区：AI 执行（M11–M17） ====================

    /**
     * 三区：调用数 / 状态四档 / 延迟 / token / 模型分布。
     *
     * @param rows 已筛选的行
     * @return 三区 VO
     */
    private AiExecutionVO aiExecution(InsightsRowLoader.LoadedRows rows) {
        int n = rows.window().windowDays();
        List<AiRow> aiRows = rows.aiRows();
        List<AiRow> aiPrev = rows.aiPrevRows();

        long total = aiRows.size();
        long real = aiRows.stream().filter(r -> InsightsRowLoader.MODE_REAL.equals(InsightsRowLoader.modeOf(r.aiMode()))).count();
        long mock = aiRows.stream().filter(r -> InsightsRowLoader.MODE_MOCK.equals(InsightsRowLoader.modeOf(r.aiMode()))).count();
        long unknownMode = total - real - mock;
        long prevTotal = aiPrev.size();

        MetricMetaVO callsMeta = MetricMetaVO.biased(
                "本期 skill_execution_log 的调用行数（按 ai_mode 拆分；ai_mode 为空归 UNKNOWN）",
                "skill_execution_log", "ai_mode, started_at",
                "偏高",
                "失败路径的 ai_mode 被硬编码为 REAL（AiRunRecorder.java:222，既有缺陷 D-1）→ "
                        + "REAL 计数偏高、UNKNOWN 偏低；本轮只读，不改写入路径");
        AiExecutionVO.CallsVO calls = new AiExecutionVO.CallsVO(
                total == 0L ? null : total,
                new AiExecutionVO.ModeCountVO(real, mock, unknownMode),
                prevTotal == 0L ? null : prevTotal,
                total == 0L ? null : InsightsBucketer.deltaText(total, prevTotal),
                "近 " + n + " 天无 AI 调用记录",
                callsMeta);

        // M12 失败率：分母固定为全部调用（降级/需人工确认/未知也是"非成功"，但不是"失败"）
        long success = countStatus(aiRows, ST_SUCCESS);
        long degraded = countStatus(aiRows, ST_DEGRADED);
        long validationFailed = countStatus(aiRows, ST_VALIDATION_FAILED);
        long failed = countStatus(aiRows, ST_FAILED);
        long unknownStatus = Math.max(0L, total - success - degraded - validationFailed - failed);
        Double failureRate = total == 0L ? null : failed / (double) total;
        long prevFailed = countStatus(aiPrev, ST_FAILED);
        Double prevFailureRate = aiPrev.isEmpty() ? null : prevFailed / (double) aiPrev.size();
        AiExecutionVO.StatusBreakdownVO statusBreakdown = new AiExecutionVO.StatusBreakdownVO(
                success, degraded, validationFailed, failed, unknownStatus,
                failureRate,
                prevFailureRate,
                failureRate == null || prevFailureRate == null
                        ? null : InsightsBucketer.deltaNumberText(failureRate, prevFailureRate, ""),
                "本期无调用，无法计算",
                MetricMetaVO.precise("failed / 全部调用数（四档并列给出，不按 ai_mode 拆）",
                        "skill_execution_log", "exec_status"));

        // M13 延迟：按模式分组，绝不混算
        AiExecutionVO.ModeMetricVO realLatency = latencyOf(aiRows, InsightsRowLoader.MODE_REAL);
        AiExecutionVO.ModeMetricVO mockLatency = latencyOf(aiRows, InsightsRowLoader.MODE_MOCK);
        AiExecutionVO.ModeMetricVO unknownLatency = latencyOf(aiRows, InsightsRowLoader.MODE_UNKNOWN);
        boolean allLatencyEmpty = realLatency.avgSeconds() == null && mockLatency.avgSeconds() == null
                && unknownLatency.avgSeconds() == null;
        AiExecutionVO.LatencyVO latency = new AiExecutionVO.LatencyVO(
                realLatency, mockLatency, unknownLatency,
                allLatencyEmpty ? "本期无调用" : null,
                MetricMetaVO.biased("按 ai_mode 分组的平均耗时（秒）；分组后才有可比性"
                                + "——Mock 毫秒级、真实模型秒级，混算的均值是废数",
                        "skill_execution_log", "latency_ms, ai_mode",
                        "偏低",
                        "REAL 组混入 Mock 的失败行（同上硬编码缺陷）→ REAL 平均延迟偏低"));

        // M15/M16 token：硬约束是"数字必须同句带覆盖率"
        AiExecutionVO.RealTokenVO realToken = realToken(aiRows, real);

        // M14 按 (model_name, mode) 分组
        AiExecutionVO.ModelDistRowVO[] distribution = modelDistribution(aiRows);

        return new AiExecutionVO(AiExecutionVO.DIMENSION_LABEL, calls, statusBreakdown, latency,
                realToken, List.of(distribution),
                new AiExecutionVO.UnavailableVO(false, COST_REASON));
    }

    /**
     * 某模式的延迟统计。
     *
     * @param aiRows 调用行
     * @param mode   模式（REAL/MOCK/UNKNOWN）
     * @return 该模式的均值与样本数
     */
    private AiExecutionVO.ModeMetricVO latencyOf(List<AiRow> aiRows, String mode) {
        List<Integer> samples = aiRows.stream()
                .filter(r -> mode.equals(InsightsRowLoader.modeOf(r.aiMode())))
                .map(AiRow::latencyMs)
                .filter(java.util.Objects::nonNull)
                .toList();
        Double avgMs = InsightsBucketer.meanOfInts(samples);
        return new AiExecutionVO.ModeMetricVO(avgMs == null ? null : avgMs / 1000.0, samples.size());
    }

    /**
     * token 卡（M15/M16）。
     *
     * @param aiRows    调用行
     * @param realCalls REAL 调用数（分母）
     * @return token 卡
     */
    private AiExecutionVO.RealTokenVO realToken(List<AiRow> aiRows, long realCalls) {
        List<AiRow> realRows = aiRows.stream()
                .filter(r -> InsightsRowLoader.MODE_REAL.equals(InsightsRowLoader.modeOf(r.aiMode())))
                .toList();
        List<AiRow> covered = realRows.stream().filter(r -> r.promptTokens() != null).toList();
        long promptSum = covered.stream().mapToLong(r -> r.promptTokens()).sum();
        long completionSum = covered.stream()
                .mapToLong(r -> r.completionTokens() == null ? 0L : r.completionTokens()).sum();
        Double coverageRate = realCalls == 0L ? null : covered.size() / (double) realCalls;
        boolean emptyState = coverageRate == null || coverageRate == 0.0;
        Long totalTokens = emptyState ? null : promptSum + completionSum;
        MetricMetaVO meta = new MetricMetaVO(MetricMetaVO.BIASED,
                "仅统计 ai_mode='REAL' 且 prompt_tokens 非 null 的行；分母 = 本期 REAL 调用数",
                "skill_execution_log", "ai_mode, prompt_tokens, completion_tokens",
                "偏低",
                "三类缺口：① Mock 恒为 null（AiRunMeta.mock()）；② 鉴权/连接/超时失败无响应体 → null；"
                        + "③ reasoning_tokens 只解析未落库（AiResponse.java:21）。→ 该值系统性偏低");
        return new AiExecutionVO.RealTokenVO(
                totalTokens,
                emptyState ? null : promptSum,
                emptyState ? null : completionSum,
                covered.size(),
                realCalls,
                coverageRate,
                emptyState,
                "本期无可用 token 数据（真实模型调用 0 次 / 均未返回用量）",
                meta);
    }

    /**
     * 按 (model_name, 模式) 分组统计（M14）。
     *
     * @param aiRows 调用行
     * @return 分组行（调用数降序，便于阅读）
     */
    private AiExecutionVO.ModelDistRowVO[] modelDistribution(List<AiRow> aiRows) {
        Map<String, List<AiRow>> groups = new LinkedHashMap<>();
        for (AiRow row : aiRows) {
            String mode = InsightsRowLoader.modeOf(row.aiMode());
            String key = (row.modelName() == null ? "\u0000" : row.modelName()) + "\u0001" + mode;
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(row);
        }
        List<AiExecutionVO.ModelDistRowVO> out = new ArrayList<>();
        for (List<AiRow> group : groups.values()) {
            AiRow first = group.get(0);
            String mode = InsightsRowLoader.modeOf(first.aiMode());
            long calls = group.size();
            long failedCount = countStatus(group, ST_FAILED);
            Double rate = calls == 0L ? null : failedCount / (double) calls;
            List<Integer> latencies = group.stream().map(AiRow::latencyMs)
                    .filter(java.util.Objects::nonNull).toList();
            Double avgMs = InsightsBucketer.meanOfInts(latencies);
            long tokensCovered = group.stream().filter(r -> r.promptTokens() != null).count();
            Long tokens = null;
            if (InsightsRowLoader.MODE_REAL.equals(mode)) {
                long sum = group.stream()
                        .filter(r -> r.promptTokens() != null)
                        .mapToLong(r -> r.promptTokens() + (r.completionTokens() == null ? 0L : r.completionTokens()))
                        .sum();
                tokens = sum;
            }
            out.add(new AiExecutionVO.ModelDistRowVO(first.modelName(), mode, calls, failedCount, rate,
                    avgMs == null ? null : avgMs / 1000.0, tokens, tokensCovered));
        }
        out.sort(Comparator.comparingLong(AiExecutionVO.ModelDistRowVO::calls).reversed()
                .thenComparing(r -> r.modelName() == null ? "" : r.modelName()));
        return out.toArray(new AiExecutionVO.ModelDistRowVO[0]);
    }

    /**
     * 按执行状态计数。
     *
     * @param aiRows 调用行
     * @param status 状态常量
     * @return 条数
     */
    private long countStatus(List<AiRow> aiRows, String status) {
        return aiRows.stream().filter(r -> status.equals(r.execStatus())).count();
    }

    // ==================== 四区：认领与交付（M18–M20） ====================

    /**
     * 四区：approve 平均等待 / 已等待最久 Top5 / 到合并耗时（恒定不可用）。
     *
     * @param rows 已筛选的行
     * @return 四区 VO
     */
    private ClaimDeliveryVO claimDelivery(InsightsRowLoader.LoadedRows rows) {
        InsightsWindow window = rows.window();

        // M18：已 approve 且两端都有时间 → 差值；仍在等的不进分母（右删失）
        List<Double> waits = new ArrayList<>();
        for (ClaimRow row : rows.claimRows()) {
            if (row.claimStatus() != com.bank.aird.enums.ClaimStatus.CLAIMED) {
                continue;
            }
            if (row.approvedAt() == null || row.approveWaitingSince() == null) {
                continue;
            }
            if (!window.contains(row.approvedAt())) {
                continue;
            }
            double days = Duration.between(row.approveWaitingSince(), row.approvedAt()).toSeconds() / 86_400.0;
            if (days >= 0) {
                waits.add(days);
            }
        }
        List<Double> prevWaits = new ArrayList<>();
        for (ClaimRow row : rows.claimRows()) {
            if (row.claimStatus() != com.bank.aird.enums.ClaimStatus.CLAIMED
                    || row.approvedAt() == null || row.approveWaitingSince() == null) {
                continue;
            }
            if (!window.containsPrevious(row.approvedAt())) {
                continue;
            }
            double days = Duration.between(row.approveWaitingSince(), row.approvedAt()).toSeconds() / 86_400.0;
            if (days >= 0) {
                prevWaits.add(days);
            }
        }
        Double avgWait = InsightsBucketer.mean(waits);
        Double prevAvgWait = InsightsBucketer.mean(prevWaits);
        ClaimDeliveryVO.ApproveWaitVO approveWait = new ClaimDeliveryVO.ApproveWaitVO(
                avgWait,
                waits.size(),
                prevAvgWait,
                InsightsBucketer.deltaNumberText(avgWait, prevAvgWait, "天"),
                "本期无已认领任务",
                MetricMetaVO.biased("本期 approve 完成的任务，其 approve_waiting_since → approved_at 的平均天数"
                                + "（分母 = 本期 approve 完成且有起止时间的任务数）",
                        "code_gen_task", "claim_status, approve_waiting_since, approved_at",
                        "偏短",
                        "REWAIT 会把 approve_waiting_since 重置为 now（CodeGenClaimService.java:248），"
                                + "异常发生前的等待被抹掉；仍在等的任务右删失，只进 Top5"));

        // M19：仍待 approve 的 Top5（快照）
        List<ClaimDeliveryVO.LongestWaitingVO.Row> waiting = new ArrayList<>();
        for (ClaimRow row : rows.claimRows()) {
            if (row.claimStatus() != com.bank.aird.enums.ClaimStatus.WAIT_APPROVE
                    || row.approveWaitingSince() == null) {
                continue;
            }
            long waitedDays = (long) Math.floor(InsightsWindow.daysBetween(row.approveWaitingSince(), rows.asOf()));
            ReqRow req = rows.reqById().get(row.requirementId());
            waiting.add(new ClaimDeliveryVO.LongestWaitingVO.Row(row.id(), row.requirementId(),
                    req == null ? null : req.code(), waitedDays, row.mrUrl(), row.leaderId()));
        }
        List<ClaimDeliveryVO.LongestWaitingVO.Row> top5 = InsightsBucketer.topN(waiting,
                Comparator.comparingLong(ClaimDeliveryVO.LongestWaitingVO.Row::waitedDays), 5);
        ClaimDeliveryVO.LongestWaitingVO longestWaiting = new ClaimDeliveryVO.LongestWaitingVO(
                top5,
                "当前无待认领任务",
                MetricMetaVO.precise("当前状态为 WAIT_APPROVE 且 approve_waiting_since 非空的任务，"
                                + "按已等待天数降序取前 5（快照）",
                        "code_gen_task", "claim_status, approve_waiting_since, leader_id, mr_url"));

        return new ClaimDeliveryVO(approveWait, longestWaiting,
                new AiExecutionVO.UnavailableVO(false, MERGE_REASON));
    }

    // ==================== 筛选下拉 ====================

    /**
     * 筛选下拉的可选项（计划与模型取"本次窗口内实际出现过的值"）。
     *
     * @param rows 已筛选的行
     * @return 筛选项
     */
    private InsightsFilterVO filters(InsightsRowLoader.LoadedRows rows) {
        Set<Long> planIds = new LinkedHashSet<>();
        for (ReqRow row : rows.reqRows()) {
            if (row.planId() != null) {
                planIds.add(row.planId());
            }
        }
        List<InsightsFilterVO.PlanOptionVO> plans = new ArrayList<>();
        if (!planIds.isEmpty()) {
            requirementPlanRepository.findAllById(planIds).forEach(plan ->
                    plans.add(new InsightsFilterVO.PlanOptionVO(plan.getId(), plan.getPlanCode(), plan.getName())));
            plans.sort(Comparator.comparing(InsightsFilterVO.PlanOptionVO::id));
        }

        List<InsightsFilterVO.StageOptionVO> stages = new ArrayList<>();
        for (MergedStageEnum stageEnum : MergedStageEnum.values()) {
            stages.add(new InsightsFilterVO.StageOptionVO(stageEnum.name(), stageEnum.getLabel(),
                    stageEnum.getOrder()));
        }
        List<InsightsFilterVO.StageOptionVO> skillStages = new ArrayList<>();
        for (SkillStageEnum stageEnum : SkillStageEnum.values()) {
            skillStages.add(new InsightsFilterVO.StageOptionVO(stageEnum.name(), stageEnum.getLabel(),
                    stageEnum.getOrder()));
        }

        // 模型名：null 不列出（页面上 null 叫「未记录」，不是一个可选模型）
        Set<String> models = new java.util.TreeSet<>();
        for (AiRow row : rows.aiRows()) {
            if (row.modelName() != null && !row.modelName().isBlank()) {
                models.add(row.modelName());
            }
        }
        return new InsightsFilterVO(List.copyOf(plans), List.copyOf(stages), List.copyOf(skillStages),
                List.copyOf(models),
                List.of(InsightsRowLoader.MODE_REAL, InsightsRowLoader.MODE_MOCK, InsightsRowLoader.MODE_UNKNOWN));
    }

    /**
     * 时间是否落在左闭右开区间。
     *
     * @param instant 待判瞬时
     * @param from    含
     * @param to      不含
     * @return 命中为 true
     */
    private boolean inRange(Instant instant, Instant from, Instant to) {
        return instant != null && !instant.isBefore(from) && instant.isBefore(to);
    }
}
