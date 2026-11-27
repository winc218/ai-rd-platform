package com.bank.aird.repository.insights;

import com.bank.aird.entity.AuditLog;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.enums.EscalationLevel;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.repository.StageApprovalRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 投影查询闸门：<b>JPQL 构造器表达式 + record 能不能在本仓跑通</b>，以及每个投影列的语义。
 *
 * <p><b>为什么这个类必须先写</b>：本仓 28 处既有 {@code @Query} 全是 {@code select 实体}
 * 或 {@code update ...}，<b>零先例</b> {@code select new ...record(...)}（现状地图 §1.1）。
 * Hibernate 6.4 理论支持 record 构造器，但"理论支持"不能当依据——真跑不通的话，
 * 5 条查询写完才发现要整体退回 {@code Object[]}，返工面覆盖整个 T03。
 * 所以先用字段最少的那条（Q-AI 的 9 列）把机制验通，再展开其余 4 条。</p>
 *
 * <p><b>为什么不仅断言"能跑"，还要逐列断言语义</b>：列顺序错位时（{@code promptTokens}
 * 取到 {@code completionTokens} 的位置）类型往往相同，<b>运行时不会报任何错</b>，
 * 只会让页面上"token 数"变成另一个数。这类错最难发现，所以每个断言都直接对列值，
 * 且用例名里带列名。这是设计 §9.2 R2-b 的硬纪律。</p>
 *
 * <p><b>造数纪律（因为"空库"不存在）</b>：测试库是
 * {@code jdbc:h2:mem:aird;...;DB_CLOSE_DELAY=-1}（{@code application-test.yml}），
 * 同 JVM 内所有 {@code @SpringBootTest} <b>共享同一个库</b>，且 {@code DataInitializer}
 * 没有 {@code @Profile}/{@code @ConditionalOn} 之类的开关（唯一跳过条件是
 * {@code if (userRepository.count() > 0) return;}）。所以本类的每一条断言都必须
 * <b>用自己的 requirementId / 主键把范围圈起来</b>，不许写"全库只有 N 行"这种依赖全局状态的断言——
 * 那种断言单跑绿、全量跑红，是最难定位的一类。<b>空的不是数据库，是断言的范围。</b></p>
 */
@SpringBootTest
@Transactional
class InsightsProjectionQueryTest {

    private static final Instant WINDOW_FROM = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant WINDOW_TO = Instant.parse("2026-12-01T00:00:00Z");

    /**
     * 主键自增器：本仓实体主键是应用层雪花（{@code common/IdGenerator}），
     * 没有 {@code @GeneratedValue}，所以测试必须自己给 id，否则 persist 直接抛
     * {@code IdentifierGenerationException}。基数取大值避免与种子数据撞。
     */
    private static final java.util.concurrent.atomic.AtomicLong ID_SEQ =
            new java.util.concurrent.atomic.AtomicLong(9_500_000_000L);

    @Autowired
    private SkillExecutionLogRepository skillExecutionLogRepository;

    @Autowired
    private RequirementRepository requirementRepository;

    @Autowired
    private StageApprovalRepository stageApprovalRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;

    /** 造一行调用留痕（只填投影会用到的列，其余留 null —— 真实数据里也大量是 null）。 */
    private SkillExecutionLog row(Long requirementId, String stage, Instant startedAt, String aiMode,
                                  String execStatus, String modelName, Integer latencyMs,
                                  Integer promptTokens, Integer completionTokens) {
        SkillExecutionLog log = new SkillExecutionLog();
        log.setId(ID_SEQ.incrementAndGet());
        log.setRequirementId(requirementId);
        log.setStage(stage);
        log.setStartedAt(startedAt);
        log.setAiMode(aiMode);
        log.setExecStatus(execStatus);
        log.setModelName(modelName);
        log.setLatencyMs(latencyMs);
        log.setPromptTokens(promptTokens);
        log.setCompletionTokens(completionTokens);
        return skillExecutionLogRepository.save(log);
    }

    @Test
    @DisplayName("Q-AI：构造器表达式 + record 能执行（本仓首次），窗口外的行被排除")
    void constructorExpressionIntoRecordWorks() {
        long reqId = 9_100_001L;
        row(reqId, "SPEC_REVIEW", Instant.parse("2026-11-10T02:00:00Z"), "REAL", "SUCCESS",
                "deepseek-chat", 1200, 300, 120);
        row(reqId, "CODE_GENERATE", Instant.parse("2026-11-20T02:00:00Z"), "MOCK", "SUCCESS",
                null, 8, null, null);
        // 窗口外（早于下界）：不得出现
        row(reqId, "SPEC_GENERATE", Instant.parse("2026-10-01T02:00:00Z"), "REAL", "SUCCESS",
                "deepseek-chat", 900, 10, 10);
        // 边界：恰好等于 toExclusive（不含）→ 不得出现
        row(reqId, "SPEC_GENERATE", WINDOW_TO, "REAL", "SUCCESS", "deepseek-chat", 900, 10, 10);

        List<AiRow> rows = skillExecutionLogRepository.findWindowRows(WINDOW_FROM, WINDOW_TO);
        List<AiRow> mine = rows.stream().filter(r -> Long.valueOf(reqId).equals(r.requirementId())).toList();

        assertEquals(2, mine.size(),
                "窗口内应为 2 行（左闭右开：>= from 且 < to）；多出来的行说明边界谓词写错了");
        assertTrue(rows.stream().allMatch(r -> r.startedAt() != null));
    }

    @Test
    @DisplayName("Q-AI 列语义：stage / aiMode / execStatus / modelName / latencyMs / promptTokens / completionTokens")
    void aiRowColumnSemantics() {
        long reqId = 9_100_002L;
        Instant startedAt = Instant.parse("2026-11-11T03:04:05Z");
        row(reqId, "TEST_REPORT", startedAt, "REAL", "FAILED", "deepseek-reasoner", 4321, 777, 88);

        AiRow aiRow = skillExecutionLogRepository.findWindowRows(WINDOW_FROM, WINDOW_TO).stream()
                .filter(r -> Long.valueOf(reqId).equals(r.requirementId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Q-AI 没返回刚写入的那一行"));

        assertEquals(reqId, aiRow.requirementId(), "列 1 应为 requirementId");
        assertEquals("TEST_REPORT", aiRow.stage(), "列 2 应为 stage（列序错位会把它显示成数字/时间）");
        assertEquals(startedAt, aiRow.startedAt(), "列 3 应为 startedAt 且瞬时不丢精度");
        assertEquals("REAL", aiRow.aiMode(), "列 4 应为 aiMode");
        assertEquals("FAILED", aiRow.execStatus(), "列 5 应为 execStatus");
        assertEquals("deepseek-reasoner", aiRow.modelName(), "列 6 应为 modelName");
        assertEquals(4321, aiRow.latencyMs(), "列 7 应为 latencyMs");
        assertEquals(777, aiRow.promptTokens(), "列 8 应为 promptTokens（与 completionTokens 交换是最常见的错位）");
        assertEquals(88, aiRow.completionTokens(), "列 9 应为 completionTokens");
    }

    @Test
    @DisplayName("Q-AI 的 null 语义：Mock 行 token 为 null 时整条查询不炸（包装类型而非基本类型）")
    void nullTokensDoNotBreakTheQuery() {
        long reqId = 9_100_003L;
        row(reqId, "CODE_GENERATE", Instant.parse("2026-11-12T01:00:00Z"), null, "FAILED",
                null, null, null, null);

        AiRow aiRow = skillExecutionLogRepository.findWindowRows(WINDOW_FROM, WINDOW_TO).stream()
                .filter(r -> Long.valueOf(reqId).equals(r.requirementId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "窗口内有 null token / null startedAt 邻居时整条查询抛异常了 —— "
                                + "AiRow 的数值字段必须是包装类型（Integer），不能是 int"));

        assertNull(aiRow.promptTokens(), "Mock 行为 null，不得被当成 0");
        assertNull(aiRow.completionTokens());
        assertNull(aiRow.latencyMs());
        assertNull(aiRow.aiMode(), "ai_mode 为 null 表示 UNKNOWN，不是空串");
        assertNotNull(aiRow.requirementId());
    }

    // ==================== Q-REQ ====================

    @Test
    @DisplayName("Q-REQ：在办 或 窗口内新建；归档且早于窗口的不返回")
    void reqRowFiltersArchivedOutsideWindow() {
        long codeSeq = 9_200_000L;
        Requirement active = requirement(codeSeq + 1, "R-INS-001", RequirementStatus.SPEC_PENDING_REVIEW,
                false, Instant.parse("2026-01-01T00:00:00Z"));
        Requirement archivedOld = requirement(codeSeq + 2, "R-INS-002", RequirementStatus.COMPLETED,
                true, Instant.parse("2026-01-02T00:00:00Z"));
        Requirement archivedNew = requirement(codeSeq + 3, "R-INS-003", RequirementStatus.COMPLETED,
                true, Instant.parse("2026-11-15T00:00:00Z"));

        List<ReqRow> rows = requirementRepository.findInsightsRows(WINDOW_FROM);
        List<Long> ids = rows.stream().map(ReqRow::id).toList();

        assertTrue(ids.contains(active.getId()), "未归档需求必须在（M3 在办存量的输入）");
        assertTrue(ids.contains(archivedNew.getId()),
                "归档但窗口内新建的也必须在，否则 M1 新建数少算");
        assertTrue(!ids.contains(archivedOld.getId()),
                "归档且早于窗口的需求不该被拖进来（避免把历史全量装进内存）");
    }

    @Test
    @DisplayName("Q-REQ 列语义：code / title / status / archived / planId / createdAt 各就各位")
    void reqRowColumnSemantics() {
        Requirement req = requirement(9_200_101L, "R-INS-101", RequirementStatus.REPORT_PENDING_CONFIRM,
                false, Instant.parse("2026-11-05T06:07:08Z"));
        req.setPlanId(4242L);
        requirementRepository.save(req);

        ReqRow row = requirementRepository.findInsightsRows(WINDOW_FROM).stream()
                .filter(r -> req.getId().equals(r.id()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Q-REQ 没返回刚写入的需求"));

        assertEquals("R-INS-101", row.code(), "列 2 应为 code（错位会把它显示成标题或状态）");
        assertEquals("需求-101", row.title(), "列 3 应为 title");
        assertEquals(RequirementStatus.REPORT_PENDING_CONFIRM, row.status(), "列 4 应为 status 枚举");
        assertEquals(Boolean.FALSE, row.archived(), "列 5 应为 archived");
        assertEquals(4242L, row.planId(), "列 6 应为 planId（计划筛选靠它）");
        assertEquals(Instant.parse("2026-11-05T06:07:08Z"), row.createdAt(), "列 7 应为 createdAt");
    }

    // ==================== Q-APPR-WIN / Q-APPR-REJ / P5 ====================

    @Test
    @DisplayName("Q-APPR-WIN 列语义：stage / action / operateTime / id / escalationLevel / respondedAt")
    void apprRowColumnSemantics() {
        long reqId = 9_300_001L;
        Instant operateTime = Instant.parse("2026-11-18T10:11:12Z");
        StageApproval saved = approval(reqId, "TEST_REPORT", StageAction.APPROVE, operateTime,
                EscalationLevel.FORCED_MANUAL, null);
        approval(reqId, "SPEC_REVIEW", StageAction.APPROVE, Instant.parse("2026-10-01T00:00:00Z"),
                null, null); // 窗口外

        List<ApprRow> rows = stageApprovalRepository.findWindowRows(WINDOW_FROM, WINDOW_TO);
        ApprRow row = rows.stream()
                .filter(r -> saved.getId().equals(r.id()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Q-APPR-WIN 没返回窗口内的留痕"));

        assertEquals(reqId, row.requirementId(), "列 1 应为 requirementId");
        assertEquals("TEST_REPORT", row.stage(), "列 2 应为 stage（列序错位会把阶段显示成动作名）");
        assertEquals(StageAction.APPROVE, row.action(), "列 3 应为 action 枚举");
        assertEquals(operateTime, row.operateTime(), "列 4 应为 operateTime");
        assertEquals(saved.getId(), row.id(), "列 5 应为 id —— 同毫秒排序的唯一兜底键，绝不能错位");
        assertEquals(EscalationLevel.FORCED_MANUAL, row.escalationLevel(), "列 6 应为 escalationLevel");
        assertNull(row.respondedAt(), "列 7 应为 respondedAt（此行为 null）");

        assertTrue(rows.stream().noneMatch(r -> Long.valueOf(reqId).equals(r.requirementId())
                        && "SPEC_REVIEW".equals(r.stage())),
                "窗口外的留痕不得出现（左闭右开）");
    }

    @Test
    @DisplayName("Q-APPR-REJ：只取指定动作 + 指定阶段，下界放开（历史打回必须可见）")
    void rejectRowsHaveOpenLowerBound() {
        long reqId = 9_300_101L;
        approval(reqId, "SPEC_REVIEW", StageAction.REJECT, Instant.parse("2025-01-01T00:00:00Z"),
                null, null); // 一年前：正是"下界必须放开"要覆盖的场景
        approval(reqId, "SPEC_REVIEW", StageAction.APPROVE, Instant.parse("2026-11-10T00:00:00Z"),
                null, null);
        approval(reqId, "CODE_GEN_REVIEW", StageAction.REJECT, Instant.parse("2026-11-10T00:00:00Z"),
                null, null); // 阶段不在 4 个卡点里

        List<ApprRow> rejects = stageApprovalRepository.findRejectRows(
                StageAction.REJECT, FOUR_GATE_STAGES, WINDOW_TO);

        List<ApprRow> mine = rejects.stream()
                .filter(r -> Long.valueOf(reqId).equals(r.requirementId())).toList();
        assertEquals(1, mine.size(),
                "应只命中 SPEC_REVIEW 的那条 REJECT：APPROVE 被 action 过滤、CODE_GEN_REVIEW 被阶段过滤");
        assertEquals("SPEC_REVIEW", mine.get(0).stage(), "列 2 应为 stage");
        assertEquals(StageAction.REJECT, mine.get(0).action(), "列 3 应为 action");
        assertEquals(Instant.parse("2025-01-01T00:00:00Z"), mine.get(0).operateTime(),
                "列 4 应为 operateTime —— 一年前的打回也必须能查到（一次通过率的分子判据）");
    }

    @Test
    @DisplayName("P5 findForcedManualBefore：只取 FORCED_MANUAL + 未响应 + 已超阈值")
    void forcedManualBeforeFiltersThreeConditions() {
        long reqId = 9_300_201L;
        Instant threshold = Instant.parse("2026-11-20T00:00:00Z");
        StageApproval hit = approval(reqId, "FEATURE_STORY", StageAction.REJECT,
                Instant.parse("2026-11-15T00:00:00Z"), EscalationLevel.FORCED_MANUAL, null);
        // 已响应 → 不该报
        approval(reqId, "FEATURE_STORY", StageAction.REJECT,
                Instant.parse("2026-11-15T00:00:00Z"), EscalationLevel.FORCED_MANUAL, threshold);
        // 未到阈值 → 不该报
        approval(reqId, "FEATURE_STORY", StageAction.REJECT,
                Instant.parse("2026-11-25T00:00:00Z"), EscalationLevel.FORCED_MANUAL, null);
        // 级别不够 → 不该报
        approval(reqId, "FEATURE_STORY", StageAction.REJECT,
                Instant.parse("2026-11-15T00:00:00Z"), EscalationLevel.WARN, null);

        List<ApprRow> rows = stageApprovalRepository.findForcedManualBefore(
                EscalationLevel.FORCED_MANUAL, threshold);
        assertEquals(1, rows.stream().filter(r -> hit.getId().equals(r.id())).count(),
                "命中行必须恰好一条；多出来说明 respondedAt / 阈值 / 级别 三个条件漏了一个");
        ApprRow row = rows.stream().filter(r -> hit.getId().equals(r.id())).findFirst().orElseThrow();
        assertEquals(EscalationLevel.FORCED_MANUAL, row.escalationLevel(), "列 6 应为 escalationLevel");
        assertEquals("FEATURE_STORY", row.stage(), "列 2 应为 stage");
    }

    // ==================== Q-AUDIT ====================

    @Test
    @DisplayName("Q-AUDIT 列语义：requirementId / stageTo / createdAt；stageTo 为空的业务审计被过滤")
    void auditHopColumnSemanticsAndNullStageToFiltered() {
        long reqId = 9_400_001L;
        Instant hopAt = Instant.parse("2026-11-08T08:08:08Z");
        AuditLog hop = audit(reqId, "STAGE_CHANGE", "SPEC_PENDING_REVIEW", hopAt);
        audit(reqId, "EXPORT", null, Instant.parse("2026-11-09T00:00:00Z")); // stageTo 为空
        audit(reqId, "STAGE_CHANGE", "SPEC_APPROVED", Instant.parse("2026-01-01T00:00:00Z")); // 早于 lookback

        List<AuditHopRow> rows = auditLogRepository.findHops(WINDOW_FROM, WINDOW_TO);
        AuditHopRow row = rows.stream()
                .filter(r -> hop.getId() != null && Long.valueOf(reqId).equals(r.requirementId())
                        && hopAt.equals(r.createdAt()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Q-AUDIT 没返回窗口内的阶段流转"));

        assertEquals(reqId, row.requirementId(), "列 1 应为 requirementId");
        assertEquals("SPEC_PENDING_REVIEW", row.stageTo(),
                "列 2 应为 stageTo（错位会把阶段显示成时间）");
        assertEquals(hopAt, row.createdAt(), "列 3 应为 createdAt");

        assertTrue(rows.stream().noneMatch(r -> Long.valueOf(reqId).equals(r.requirementId())
                        && r.createdAt().equals(Instant.parse("2026-11-09T00:00:00Z"))),
                "stageTo 为空的审计必须被过滤：把它算进阶段停留会产生 0 秒假段落，Top3 被噪声占满");
        assertTrue(rows.stream().noneMatch(r -> Long.valueOf(reqId).equals(r.requirementId())
                        && r.createdAt().equals(Instant.parse("2026-01-01T00:00:00Z"))),
                "早于 lookbackFrom 的流转不得返回");
    }

    @Test
    @DisplayName("最新审计：既有 findAllByOrderByCreatedAtDescIdDesc 的 created_at DESC, id DESC 双键顺序")
    void latestAuditUsesDoubleKeyOrdering() {
        long reqId = 9_400_101L;
        Instant sameMillisecond = Instant.parse("2026-11-19T12:00:00Z");
        // 同一毫秒两条：id 大的必须先被取到（只按 created_at 排序时谁在前由物理顺序决定）
        AuditLog smaller = audit(reqId, "DATA_PURGE", null, sameMillisecond);
        AuditLog bigger = audit(reqId, "CLAIM", null, sameMillisecond);
        assertTrue(bigger.getId() > smaller.getId());

        // 再插一条更早的，确认排序键是 created_at 优先
        AuditLog old = audit(reqId, "OLD", null, Instant.parse("2026-01-01T00:00:00Z"));

        /*
         * 【为什么断言"这三行的相对顺序"而不是"全库第一行就是我这条"】
         * 测试库是 jdbc:h2:mem:aird;DB_CLOSE_DELAY=-1（application-test.yml），同 JVM 内所有
         * @SpringBootTest 共享同一个库，且 DataInitializer 没有任何 @Profile/@ConditionalOn
         * 跳过条件（唯一出口是 `if (userRepository.count() > 0) return;`）。所以"全库最新一条"
         * 这件事不由本用例决定：别的用例只要提交过一条 created_at = now 的审计，
         * 全局第一行就不是我写的这条——用例会在全量跑时红、单跑时绿，正是最难查的那类。
         * 判据要的是"排序语义对不对"，那就只断自己这三行的相对位置：
         *   bigger(id 大) 必须排在 smaller(id 小) 之前  → 证明 id 兜底生效
         *   OLD(时间早)   必须排在两者之后              → 证明 created_at 是首要键
         * 消费方（T04 的 self-check）用 PageRequest.of(0,1) 取全局第一条，语义一致。
         */
        List<Long> orderedIds = auditLogRepository
                .findAllByOrderByCreatedAtDescIdDesc(PageRequest.of(0, 2_000))
                .getContent().stream()
                .map(AuditLog::getId)
                .toList();

        int biggerIdx = orderedIds.indexOf(bigger.getId());
        int smallerIdx = orderedIds.indexOf(smaller.getId());
        int oldIdx = orderedIds.indexOf(old.getId());
        assertTrue(biggerIdx >= 0 && smallerIdx >= 0 && oldIdx >= 0,
                "自己造的三条审计不在前 2000 条里，无法判定顺序 —— 先查造数（id 是否被别的用例占掉）"
                        + "或表膨胀（audit_log 是否已超 2000 行），不要直接去改断言。"
                        + "实测下标：" + biggerIdx + "/" + smallerIdx + "/" + oldIdx);
        assertTrue(biggerIdx < smallerIdx,
                "同毫秒必须由 id 倒序兜底：id 大的排前面。若顺序反了，横幅会随机闪（设计 §0.3）");
        assertTrue(smallerIdx < oldIdx,
                "created_at 是首要排序键：更早的行必须排在后面");
    }

    // ==================== Q-CLAIM ====================

    @Test
    @DisplayName("Q-CLAIM 列语义：claimStatus / approveWaitingSince / approvedAt / leaderId / mrUrl")
    void claimRowColumnSemantics() {
        long reqId = 9_500_001L;
        Instant waitingSince = Instant.parse("2026-11-17T09:00:00Z");
        Instant approvedAt = Instant.parse("2026-11-19T09:00:00Z");
        CodeGenTask claimed = task(reqId, ClaimStatus.CLAIMED, waitingSince, approvedAt, 777L,
                "https://gitlab.example.com/mr/12");
        task(reqId, null, null, null, null, null); // 未进认领流程 → 不返回

        List<ClaimRow> rows = codeGenTaskRepository.findClaimRows();
        ClaimRow row = rows.stream()
                .filter(r -> claimed.getId().equals(r.id()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Q-CLAIM 没返回认领任务"));

        assertEquals(reqId, row.requirementId(), "列 2 应为 requirementId");
        assertEquals(ClaimStatus.CLAIMED, row.claimStatus(), "列 3 应为 claimStatus 枚举");
        assertEquals(waitingSince, row.approveWaitingSince(), "列 4 应为 approveWaitingSince（M18 起点）");
        assertEquals(approvedAt, row.approvedAt(), "列 5 应为 approvedAt（M18 终点）");
        assertEquals(777L, row.leaderId(), "列 6 应为 leaderId（P1 的 targetUserId）");
        assertEquals("https://gitlab.example.com/mr/12", row.mrUrl(), "列 7 应为 mrUrl");

        assertEquals(1, rows.stream().filter(r -> Long.valueOf(reqId).equals(r.requirementId())).count(),
                "claimStatus 为空的任务不得出现（它与四张卡都无关）");
    }

    // ==================== 造数工具 ====================

    /** 4 个卡点阶段（①③④⑧），与设计 §3.2 的 FOUR_GATE_STAGES 同义。 */
    private static final List<String> FOUR_GATE_STAGES = List.of(
            "REQUIREMENT_REVIEW", "SPEC_REVIEW", "FEATURE_STORY", "TEST_REPORT");

    private Requirement requirement(long id, String code, RequirementStatus status,
                                    boolean archived, Instant createdAt) {
        Requirement req = new Requirement();
        req.setId(id);
        req.setCode(code);
        req.setTitle("需求-" + code.substring(code.lastIndexOf('-') + 1));
        req.setStatus(status);
        req.setArchived(archived);
        req.setCreatedAt(createdAt);
        req.setUpdatedAt(createdAt);
        return requirementRepository.save(req);
    }

    private StageApproval approval(long requirementId, String stage, StageAction action, Instant operateTime,
                                   EscalationLevel level, Instant respondedAt) {
        StageApproval approval = new StageApproval();
        approval.setId(ID_SEQ.incrementAndGet());
        approval.setRequirementId(requirementId);
        approval.setStage(stage);
        approval.setAction(action);
        approval.setOperateTime(operateTime);
        approval.setEscalationLevel(level);
        approval.setRespondedAt(respondedAt);
        return stageApprovalRepository.save(approval);
    }

    private AuditLog audit(long requirementId, String action, String stageTo, Instant createdAt) {
        AuditLog log = new AuditLog();
        log.setId(ID_SEQ.incrementAndGet());
        log.setRequirementId(requirementId);
        log.setAction(action);
        log.setStageTo(stageTo);
        log.setCreatedAt(createdAt);
        return auditLogRepository.save(log);
    }

    private CodeGenTask task(long requirementId, ClaimStatus claimStatus, Instant waitingSince,
                             Instant approvedAt, Long leaderId, String mrUrl) {
        CodeGenTask task = new CodeGenTask();
        task.setId(ID_SEQ.incrementAndGet());
        task.setRequirementId(requirementId);
        task.setClaimStatus(claimStatus);
        task.setApproveWaitingSince(waitingSince);
        task.setApprovedAt(approvedAt);
        task.setLeaderId(leaderId);
        task.setMrUrl(mrUrl);
        return codeGenTaskRepository.save(task);
    }
}
