package com.bank.aird.service.insights;

import com.bank.aird.dto.insights.AiExecutionVO;
import com.bank.aird.dto.insights.ClaimDeliveryVO;
import com.bank.aird.dto.insights.DwellRowVO;
import com.bank.aird.dto.insights.FirstPassRowVO;
import com.bank.aird.dto.insights.InsightsSummaryVO;
import com.bank.aird.dto.insights.StageQualityVO;
import com.bank.aird.dto.insights.ThroughputVO;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.entity.StageBlockRecord;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.enums.EscalationLevel;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.StageBlockRecordRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 逐指标口径（T03 判据 1 / 1b / 4）。
 *
 * <p><b>为什么直接调 service 而不是打 HTTP</b>：本类要验的是"给这些行、算出什么数"。
 * 走 HTTP 的话测试数据必须<b>提交</b>（跨事务不可见），会把公共测试库污染成
 * "别的用例时红时绿"；而 {@code @Transactional} 测试里同事务的 save 对同线程的查询可见，
 * 正好可以既造数又不留痕。权限与 404/403 已由 T01 的 {@code InsightsApiPermissionTest}
 * 用真实 HTTP 覆盖，不需要在这里重复。</p>
 *
 * <p><b>隔离手段：用 planId 当聚合边界</b>。测试库是共享的（
 * {@code jdbc:h2:mem:aird;DB_CLOSE_DELAY=-1}，{@code DataInitializer} 无
 * {@code @Profile}/{@code @ConditionalOn}），所以"全库只有 N 行"永远不成立。
 * 本类所有需求都挂在 {@link #PLAN_ID} 这个只属于本用例的计划下，
 * 服务端按 planId 过滤后，聚合结果就只包含本用例造的行。<b>空的不是数据库，是聚合范围。</b></p>
 */
@SpringBootTest
@Transactional
class InsightsSummaryMetricTest {

    /** 本用例专属计划 ID（不建计划行：筛选只比对 id，下拉为空是允许的）。 */
    private static final long PLAN_ID = 9_910_001L;

    /** 固定的"现在"：北京时间 2026-11-26 10:00。所有相对时间都以它推算。 */
    private static final Instant NOW = OffsetDateTime.parse("2026-11-26T10:00:00+08:00").toInstant();

    /** 造数主键自增（本仓实体无 @GeneratedValue，必须自己给）。 */
    private static final AtomicLong ID_SEQ = new AtomicLong(9_910_000_000L);

    @Autowired
    private InsightsSummaryService summaryService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private StageApprovalRepository stageApprovalRepository;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private SkillExecutionLogRepository skillExecutionLogRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private StageBlockRecordRepository stageBlockRecordRepository;
    @Autowired
    private TestReportIngestRepository testReportIngestRepository;

    private Long reqAId;
    private Long reqBId;
    private Long reqCId;

    private static Instant beijing(String localDateTime) {
        return OffsetDateTime.parse(localDateTime + "+08:00").toInstant();
    }

    /**
     * 造一套覆盖四区全部指标的固定场景。
     *
     * <p>A：报告待确认（人工卡点），10 天前创建，①③ 走过、⑧ 已通过 → 用于 M2/M4/M6；
     * B：已完成，20 天前创建，没有任何报告回执 → 用于 M9 的 noReport；
     * C：需规待评审（人工卡点），2 天前创建，卡在 ③ → 用于 M5 的未结束段、M7、M8。</p>
     */
    @BeforeEach
    void seed() {
        Requirement a = requirement("R-INS-A", RequirementStatus.REPORT_PENDING_CONFIRM,
                beijing("2026-11-16T09:00:00"));
        Requirement b = requirement("R-INS-B", RequirementStatus.COMPLETED,
                beijing("2026-11-06T09:00:00"));
        Requirement c = requirement("R-INS-C", RequirementStatus.SPEC_PENDING_REVIEW,
                beijing("2026-11-24T09:00:00"));
        reqAId = a.getId();
        reqBId = b.getId();
        reqCId = c.getId();

        // A：③ 先被打回一次，再通过 → ③ 的一次通过率 = 0/1
        approval(reqAId, "SPEC_REVIEW", StageAction.REJECT, beijing("2026-11-17T09:00:00"),
                null, null);
        approval(reqAId, "SPEC_REVIEW", StageAction.APPROVE, beijing("2026-11-18T09:00:00"),
                null, null);
        // A：⑧ 通过 → M2 = 1，M4 = (11-25) - (11-16) = 9 天
        approval(reqAId, "TEST_REPORT", StageAction.APPROVE, beijing("2026-11-25T09:00:00"),
                null, null);
        // C：连续打回达上限且未响应 → M7 total=1 / unresponded=1
        approval(reqCId, "SPEC_REVIEW", StageAction.REJECT, beijing("2026-11-23T09:00:00"),
                EscalationLevel.FORCED_MANUAL, null);

        // 阶段流转：A 走 ③→③已通过（闭合段 5 天）；C 走 ②→③（未结束段，从 11-02 卡到现在）
        hop(reqAId, "SPEC_PENDING_REVIEW", beijing("2026-11-20T09:00:00"));
        hop(reqAId, "SPEC_APPROVED", beijing("2026-11-25T09:00:00"));
        hop(reqCId, "SPEC_GENERATING", beijing("2026-11-01T10:00:00"));
        hop(reqCId, "SPEC_PENDING_REVIEW", beijing("2026-11-02T10:00:00"));

        // AI 调用：3 REAL（1 条失败且无 token）+ 1 MOCK → M11/M12/M13/M15
        ai(reqAId, "SPEC_REVIEW", "REAL", "SUCCESS", "m1", 1000, 100, 50,
                beijing("2026-11-20T10:00:00"));
        ai(reqAId, "SPEC_REVIEW", "REAL", "SUCCESS", "m1", 2000, 200, 100,
                beijing("2026-11-21T10:00:00"));
        ai(reqAId, "CODE_GENERATE", "REAL", "FAILED", "m1", null, null, null,
                beijing("2026-11-22T10:00:00"));
        ai(reqAId, "CODE_GENERATE", "MOCK", "SUCCESS", null, 5, null, null,
                beijing("2026-11-23T10:00:00"));

        // 认领：1 条已 approve（等待 8 天）、1 条仍待 approve（已等 5 天）
        claim(reqAId, ClaimStatus.CLAIMED, beijing("2026-11-15T09:00:00"),
                beijing("2026-11-23T09:00:00"), 71L, "https://gitlab.example.com/mr/1");
        claim(reqBId, ClaimStatus.WAIT_APPROVE, beijing("2026-11-21T09:00:00"),
                null, 72L, null);

        // 阻断：C 有一条未处置
        StageBlockRecord block = new StageBlockRecord();
        block.setId(ID_SEQ.incrementAndGet());
        block.setRequirementId(reqCId);
        block.setStage(MergedStageEnum.SPEC_REVIEW);
        block.setCreatedAt(beijing("2026-11-24T09:00:00"));
        stageBlockRecordRepository.save(block);

        // 报告：A 有一份成立且归属已校验的报告；B 一份都没有
        ingest(reqAId, TestReportIngest.ReceiptState.PASS, TestReportIngest.Ownership.VERIFIED);
    }

    /** 跑一次 summary（窗口 30 天、只筛本用例的计划）。 */
    private InsightsSummaryVO summary() {
        return summaryService.summary(30, NOW, PLAN_ID, null, null, null, null);
    }

    // ==================== 判据 1：契约与维度标签 ====================

    @Test
    @DisplayName("判据1：windowDays==30；二区/三区维度标签逐字正确（AC13 服务端半边）")
    void contractAndDimensionLabels() {
        InsightsSummaryVO vo = summary();
        assertEquals(30, vo.window().windowDays());
        assertEquals("Asia/Shanghai", vo.window().zoneLabel());
        assertEquals("8 阶段 · 需求级", vo.stageQuality().dimensionLabel(),
                "维度标签必须逐字一致：二区按需求计、三区按调用计，分母不同名不可比");
        assertEquals("11 Skill 阶段 · 调用级", vo.aiExecution().dimensionLabel());
        assertNotNull(vo.asOf(), "asOf 必须有值（页面要写「数据截至 X」）");
        assertEquals(NOW, vo.asOf(), "asOf 必须是调用方给的同一个时刻，四区共用");
    }

    @Test
    @DisplayName("判据1b：scanStats 六项齐全（字段名与 self-check 的 windowScan 同一个 record）")
    void scanStatsHasSixCounters() {
        var scan = summary().scanStats();
        assertEquals(30, scan.windowDays());
        assertEquals(4L, scan.aiRows(), "本用例 4 条调用");
        assertTrue(scan.reqRows() >= 3L, "reqRows 至少包含本用例的 3 个需求，实为 " + scan.reqRows());
        assertTrue(scan.approvalRows() >= 4L, "approvalRows 至少包含本用例的 4 条留痕");
        assertTrue(scan.auditRows() >= 4L, "auditRows 至少包含本用例的 4 条流转");
        assertTrue(scan.claimRows() >= 2L, "claimRows 至少包含本用例的 2 条认领");
        assertTrue(scan.ingestRows() >= 1L, "ingestRows 至少包含本用例的 1 份回执");
        assertFalse(scan.slowWarning(), "这点数据不该触发慢查询警告");
        assertNull(scan.slowWarningText());
    }

    // ==================== 一区：M1–M4 ====================

    @Test
    @DisplayName("一区 M1：窗口内新建 3 个；M3 在办存量 2（已完成的不算）")
    void throughputCreatedAndInProgress() {
        ThroughputVO t = summary().throughput();
        assertEquals(3L, t.created().value(), "A/B/C 都在 30 天窗口内创建");
        assertEquals(2L, t.inProgress().value(),
                "A（报告待确认）与 C（需规待评审）在办；B 已完成是终态，不计入");
        assertNull(t.inProgress().deltaText(), "在办存量是快照，不得有环比（前端显示「快照」）");
    }

    @Test
    @DisplayName("一区 M2/M4：完成 1 个（按需求去重），平均周期 9 天、样本 1")
    void throughputCompletedAndCycle() {
        ThroughputVO t = summary().throughput();
        assertEquals(1L, t.completed().value(), "只有 A 在 ⑧ 被 APPROVE");
        assertEquals(9.0, t.avgCycleDays().value(), 1e-9,
                "A 创建 11-16 09:00、⑧ 确认 11-25 09:00 → 恰好 9 天");
        assertEquals(1L, t.avgCycleDays().sampleSize());
        assertNotNull(t.avgCycleDays().emptyText());
    }

    // ==================== 二区：M5–M10 ====================

    @Test
    @DisplayName("二区 M6：③ 先被打回再通过 → 一次通过率 0.0 且分母 n=1；①②无记录 → rate==null")
    void firstPassRatePerStage() {
        List<FirstPassRowVO> rows = summary().stageQuality().firstPassByStage();
        assertEquals(4, rows.size(), "固定 4 行（①③④⑧），不许因为没数据就少画一行");

        FirstPassRowVO specReview = rows.stream().filter(r -> "SPEC_REVIEW".equals(r.stage())).findFirst()
                .orElseThrow();
        assertEquals(1L, specReview.pairs(), "分母是「本期在该阶段被确认的需求数」");
        assertEquals(0L, specReview.firstPass(), "A 在 11-17 被打回过，11-18 的通过不算一次通过");
        assertEquals(0.0, specReview.rate(), 1e-9);

        FirstPassRowVO requirementReview = rows.stream()
                .filter(r -> "REQUIREMENT_REVIEW".equals(r.stage())).findFirst().orElseThrow();
        assertNull(requirementReview.rate(),
                "本期 ① 没有确认记录 → rate 必须 null（不是 0.0、不是 1.0 —— AC3）");
        assertEquals("本期无确认记录", requirementReview.emptyText());
    }

    @Test
    @DisplayName("二区 M5：卡在 ③ 已 24 天仍未流转 → 必须进 Top1 且 openSegments==1（R7）")
    void dwellTopIncludesOpenSegment() {
        StageQualityVO q = summary().stageQuality();
        assertFalse(q.dwellTop3().isEmpty(), "有流转记录时 Top3 不该为空");
        DwellRowVO top = q.dwellTop3().get(0);
        assertEquals("SPEC_REVIEW", top.stage(),
                "只统计已闭合段会让「最堵的那个」恰好缺席——它在等，所以没有闭合段（设计 §9.2 R7）");
        assertEquals(2L, top.sampleSize(), "SPEC_REVIEW 有 2 段：A 的闭合段 + C 的未结束段");
        assertEquals(1L, top.openSegments(), "其中 1 段仍在停留");
        assertEquals(14.5, top.avgDays(), 1e-9, "(5 + 24) / 2 = 14.5 天");
        assertTrue(q.dwellNote().contains("1 条仍在停留中的段"), "实际：" + q.dwellNote());
    }

    @Test
    @DisplayName("二区 M7/M8：打回升级 1 条未响应；未处置阻断 1 条")
    void escalationAndBlocks() {
        StageQualityVO q = summary().stageQuality();
        assertEquals(1L, q.escalation().total());
        assertEquals(1L, q.escalation().unresponded());
        assertEquals(1L, q.blocks().openCount());
    }

    @Test
    @DisplayName("二区 M9：A 有可用报告、B 一份都没有 → total=1 且 noReport=1、notVerified=0")
    void reportMissingSplitsTwoSubCounts() {
        StageQualityVO.ReportMissingVO m9 = summary().stageQuality().reportMissing();
        assertEquals(1L, m9.total(), "候选是 A（报告待确认）与 B（已完成）");
        assertEquals(1L, m9.noReport(), "B 一行回执都没有");
        assertEquals(0L, m9.notVerified(), "A 的回执成立且归属已校验 → 不算缺失");
        assertNull(m9.previousTotal(),
                "previousTotal 恒 null：需求状态是快照，没有「上期某需求处于哪个阶段」的历史，编一个就是假环比");
    }

    @Test
    @DisplayName("二区 M10：卡在 ③ 已 24 天 → 进清单；查不到进入时刻但有流转 → approximate 且排最前")
    void stalledGatesOrdering() {
        StageQualityVO.StalledGatesVO m10 = summary().stageQuality().stalledGates();
        assertEquals(2, m10.items().size(), "C 与 A 都该进清单（A 的进入时刻查不到 → 按下界）");
        assertTrue(m10.items().get(0).approximate(),
                "approximate（真实等待只会更长）必须排最前：最坏的不能被挤到后面");
        assertEquals(90L, m10.items().get(0).waitedDays(),
                "下界取 stall-lookback-days（默认 90），不许猜具体值");
        assertEquals(0L, m10.undecidable(), "两条需求都有流转记录，不存在不可判定");
        var c = m10.items().stream().filter(i -> reqCId.equals(i.requirementId())).findFirst().orElseThrow();
        assertFalse(c.approximate());
        assertEquals(24L, c.waitedDays(), "C 从 11-02 09:00 卡到 11-26 10:00 = 24 天");
        assertEquals("SPEC_REVIEW", c.stage());
    }

    // ==================== 三区：M11–M16 ====================

    @Test
    @DisplayName("三区 M11：4 次调用，按模式拆分 REAL=3 / MOCK=1 / UNKNOWN=0")
    void callsSplitByMode() {
        AiExecutionVO.CallsVO calls = summary().aiExecution().calls();
        assertEquals(4L, calls.total());
        assertEquals(3L, calls.byMode().REAL());
        assertEquals(1L, calls.byMode().MOCK());
        assertEquals(0L, calls.byMode().UNKNOWN());
    }

    @Test
    @DisplayName("三区 M12：失败率分母是全部调用（1/4），不是 1/(成功+失败)")
    void failureRateDenominatorIsAllCalls() {
        AiExecutionVO.StatusBreakdownVO s = summary().aiExecution().statusBreakdown();
        assertEquals(3L, s.success());
        assertEquals(1L, s.failed());
        assertEquals(0.25, s.failureRate(), 1e-9,
                "若写成 failed/(success+failed) 会得到 1/4 之外的数（R10）；"
                        + "本用例成功 3、失败 1、总数 4 → 1/4");
        assertEquals(0L, s.degraded());
        assertEquals(0L, s.unknown());
    }

    @Test
    @DisplayName("三区 M13：延迟按模式分组，REAL=1.5s（不含 null 样本）、MOCK=0.005s")
    void latencyGroupedByMode() {
        AiExecutionVO.LatencyVO l = summary().aiExecution().latency();
        assertEquals(2L, l.REAL().samples(), "REAL 的 3 条里那条失败行 latency 为 null，不进样本");
        assertEquals(1.5, l.REAL().avgSeconds(), 1e-9, "(1000+2000)/2 ms = 1.5 s");
        assertEquals(0.005, l.MOCK().avgSeconds(), 1e-9);
        assertNull(l.UNKNOWN().avgSeconds(), "没有 UNKNOWN 调用 → null，不是 0");
        assertEquals(0L, l.UNKNOWN().samples());
    }

    @Test
    @DisplayName("三区 M15/M16：token 只算 REAL 且有值的行，覆盖率必须同句给出")
    void realTokenCoverage() {
        AiExecutionVO.RealTokenVO t = summary().aiExecution().realToken();
        assertEquals(2L, t.coveredCalls(), "3 条 REAL 里 2 条有 token");
        assertEquals(3L, t.totalRealCalls());
        assertEquals(2.0 / 3.0, t.coverageRate(), 1e-9);
        assertFalse(t.emptyState());
        assertEquals(450L, t.totalTokens(), "(100+50) + (200+100) = 450");
        assertEquals(300L, t.promptTokens());
        assertEquals(150L, t.completionTokens());
    }

    @Test
    @DisplayName("三区 M14：按模型分布，MOCK 组的 totalTokens 必须是 null（不把 Mock 算进真实用量）")
    void modelDistributionExcludesMockTokens() {
        List<AiExecutionVO.ModelDistRowVO> dist = summary().aiExecution().modelDistribution();
        assertEquals(2, dist.size(), "m1|REAL 与 null|MOCK 两组");
        AiExecutionVO.ModelDistRowVO real = dist.stream()
                .filter(r -> "REAL".equals(r.aiMode())).findFirst().orElseThrow();
        assertEquals("m1", real.modelName());
        assertEquals(3L, real.calls());
        assertEquals(1L, real.failed());
        assertEquals(450L, real.totalTokens());
        AiExecutionVO.ModelDistRowVO mock = dist.stream()
                .filter(r -> "MOCK".equals(r.aiMode())).findFirst().orElseThrow();
        assertNull(mock.modelName(), "未记录模型的组 modelName 为 null，前端显示「未记录」");
        assertNull(mock.totalTokens(), "MOCK 组不得有 token 数");
    }

    @Test
    @DisplayName("三区 M17：金额成本恒定不可用（available=false 且 reason 非空）")
    void costIsAlwaysUnavailable() {
        AiExecutionVO.UnavailableVO cost = summary().aiExecution().costUnavailable();
        assertFalse(cost.available());
        assertFalse(cost.reason().isBlank());
    }

    // ==================== 四区：M18–M20 ====================

    @Test
    @DisplayName("四区 M18：approve 平均等待 8 天；M19 Top5 首条已等 5 天")
    void claimDeliveryMetrics() {
        ClaimDeliveryVO d = summary().claimDelivery();
        assertEquals(8.0, d.approveWait().avgDays(), 1e-9, "11-15 09:00 → 11-23 09:00 = 8 天");
        assertEquals(1L, d.approveWait().sampleSize());
        assertEquals(1, d.longestWaiting().items().size(), "只有 1 条 WAIT_APPROVE");
        assertEquals(5L, d.longestWaiting().items().get(0).waitedDays(), "11-21 09:00 → 11-26 10:00 = 5 天");
        assertEquals("R-INS-B", d.longestWaiting().items().get(0).requirementCode(),
                "requirementCode 由 reqById 补齐（Q-REQ 命中）");
        assertFalse(d.mergeDuration().available(), "无 merged_at → 恒不可用");
    }

    // ==================== 筛选与空态 ====================

    @Test
    @DisplayName("筛选：skillStage 只影响三区（一区数字不变）；aiMode=MOCK 只留 1 条")
    void filtersAreScopedToTheirSection() {
        InsightsSummaryVO all = summary();
        InsightsSummaryVO mockOnly = summaryService.summary(30, NOW, PLAN_ID, null, null, null, "MOCK");
        assertEquals(all.throughput().created().value(), mockOnly.throughput().created().value(),
                "aiMode 筛选只影响三区，一区必须完全不变（PRD §4.4）");
        assertEquals(1L, mockOnly.aiExecution().calls().total());

        InsightsSummaryVO specStage = summaryService.summary(30, NOW, PLAN_ID, "SPEC_REVIEW", null, null, null);
        assertEquals(all.aiExecution().calls().total(), specStage.aiExecution().calls().total(),
                "8 阶段筛选只影响二区");
        FirstPassRowVO other = specStage.stageQuality().firstPassByStage().stream()
                .filter(r -> "TEST_REPORT".equals(r.stage())).findFirst().orElseThrow();
        assertNull(other.rate(), "被筛掉的阶段给空态，不隐藏行");
        assertEquals(all.stageQuality().blocks().openCount(), specStage.stageQuality().blocks().openCount());
    }

    @Test
    @DisplayName("空态（判据4）：不存在的计划 → 一~四区全 null/空，且没有任何 0 被当成数据")
    void emptyAggregateWhenNoRows() {
        long absentPlan = 9_919_999L;
        InsightsSummaryVO vo = summaryService.summary(30, NOW, absentPlan, null, null, null, null);

        assertNull(vo.throughput().created().value(), "空集必须是 null，不是 0（PRD §4.3）");
        assertNull(vo.throughput().completed().value());
        assertNull(vo.throughput().inProgress().value());
        assertNull(vo.throughput().avgCycleDays().value());
        assertEquals(0L, vo.throughput().avgCycleDays().sampleSize(), "样本数 0 是真实的，不是空态文案");
        assertFalse(vo.throughput().created().emptyText().isBlank(), "空态必须有文案");
        assertNull(vo.throughput().created().deltaText());

        assertNull(vo.stageQuality().escalation().total());
        assertNull(vo.stageQuality().blocks().openCount());
        assertNull(vo.stageQuality().reportMissing().total());
        assertTrue(vo.stageQuality().dwellTop3().isEmpty());
        assertTrue(vo.stageQuality().stalledGates().items().isEmpty());

        assertNull(vo.aiExecution().calls().total());
        assertNull(vo.aiExecution().statusBreakdown().failureRate(),
                "没有调用时失败率是 null，不是 0%");
        assertNull(vo.aiExecution().realToken().totalTokens(),
                "空态绝不显示 0 tokens（PRD §4.5 场景E）");
        assertTrue(vo.aiExecution().realToken().emptyState());
        assertTrue(vo.aiExecution().modelDistribution().isEmpty());

        assertNull(vo.claimDelivery().approveWait().avgDays());
        assertTrue(vo.claimDelivery().longestWaiting().items().isEmpty());

        assertEquals(0L, vo.scanStats().aiRows(), "扫描行数就该是 0——这里 0 是真实的，不是空态");
        assertFalse(vo.scanStats().slowWarning());
    }

    @Test
    @DisplayName("banners：三个计数齐全（AC8 要求同屏），判定依据是一句可读的说明")
    void bannersCarryThreeCounts() {
        var banners = summary().banners();
        assertNotNull(banners.purgeCounts());
        assertTrue(banners.purgeCounts().requirement() >= 3L,
                "三个计数必须真实（至少含本用例的 3 个需求），实为 " + banners.purgeCounts().requirement());
        assertFalse(banners.emptyDatabase(), "库里有数据，不是场景 B");
    }

    // ==================== 造数工具 ====================

    private Requirement requirement(String code, RequirementStatus status, Instant createdAt) {
        Requirement req = new Requirement();
        req.setId(ID_SEQ.incrementAndGet());
        req.setCode(code);
        req.setTitle("需求-" + code);
        req.setStatus(status);
        req.setArchived(false);
        req.setPlanId(PLAN_ID);
        req.setCreatedAt(createdAt);
        req.setUpdatedAt(createdAt);
        return requirementRepository.save(req);
    }

    private void approval(Long requirementId, String stage, StageAction action, Instant operateTime,
                          EscalationLevel level, Instant respondedAt) {
        StageApproval row = new StageApproval();
        row.setId(ID_SEQ.incrementAndGet());
        row.setRequirementId(requirementId);
        row.setStage(stage);
        row.setAction(action);
        row.setOperateTime(operateTime);
        row.setEscalationLevel(level);
        row.setRespondedAt(respondedAt);
        stageApprovalRepository.save(row);
    }

    private void hop(Long requirementId, String stageTo, Instant createdAt) {
        AuditLog row = new AuditLog();
        row.setId(ID_SEQ.incrementAndGet());
        row.setRequirementId(requirementId);
        row.setAction("STAGE_CHANGE");
        row.setStageTo(stageTo);
        row.setCreatedAt(createdAt);
        auditLogRepository.save(row);
    }

    private void ai(Long requirementId, String stage, String aiMode, String execStatus, String modelName,
                    Integer latencyMs, Integer promptTokens, Integer completionTokens, Instant startedAt) {
        SkillExecutionLog row = new SkillExecutionLog();
        row.setId(ID_SEQ.incrementAndGet());
        row.setRequirementId(requirementId);
        row.setStage(stage);
        row.setAiMode(aiMode);
        row.setExecStatus(execStatus);
        row.setModelName(modelName);
        row.setLatencyMs(latencyMs);
        row.setPromptTokens(promptTokens);
        row.setCompletionTokens(completionTokens);
        row.setStartedAt(startedAt);
        skillExecutionLogRepository.save(row);
    }

    private void claim(Long requirementId, ClaimStatus status, Instant waitingSince, Instant approvedAt,
                       Long leaderId, String mrUrl) {
        CodeGenTask task = new CodeGenTask();
        task.setId(ID_SEQ.incrementAndGet());
        task.setRequirementId(requirementId);
        task.setClaimStatus(status);
        task.setApproveWaitingSince(waitingSince);
        task.setApprovedAt(approvedAt);
        task.setLeaderId(leaderId);
        task.setMrUrl(mrUrl);
        codeGenTaskRepository.save(task);
    }

    private void ingest(Long requirementId, TestReportIngest.ReceiptState state,
                        TestReportIngest.Ownership ownership) {
        TestReportIngest row = new TestReportIngest();
        row.setId(ID_SEQ.incrementAndGet());
        row.setRequirementId(requirementId);
        row.setStage(MergedStageEnum.TEST_REPORT);
        row.setReceiptState(state);
        row.setOwnership(ownership);
        testReportIngestRepository.save(row);
    }
}
