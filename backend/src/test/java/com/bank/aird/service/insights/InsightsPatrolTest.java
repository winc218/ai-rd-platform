package com.bank.aird.service.insights;

import com.bank.aird.dto.insights.PatrolItemVO;
import com.bank.aird.dto.insights.PatrolVO;
import com.bank.aird.dto.insights.ThresholdVO;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.entity.StageBlockRecord;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.enums.EscalationLevel;
import com.bank.aird.enums.GenerationState;
import com.bank.aird.enums.GenerationTrigger;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.RoleEnum;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.StageBlockRecordRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 巡检 P1–P7 的命中与不命中（T04 判据 3 / 4 / 4b / 5）。
 *
 * <p><b>每类都成对验：一条命中 + 一条不命中</b>。只验命中等于只验了"能报"，
 * 验不出"阈值边界"——而巡检最坏的失效方式恰恰是<b>长期误报</b>：用户会关掉它，之后真事也没人看。
 * 所以阈值边界（刚好超 / 刚好不到）是必测项。</p>
 *
 * <p><b>断言一律按 {@code requirementId} 圈范围</b>：测试库被种子填满且共享，
 * 全库级断言（"items.size()==1"）单跑绿、全量跑红。见
 * {@code InsightsProjectionQueryTest} 类注释里同一纪律。</p>
 */
@SpringBootTest
@Transactional
class InsightsPatrolTest {

    private static final AtomicLong ID_SEQ = new AtomicLong(9_920_000_000L);

    @Autowired
    private InsightsPatrolService patrolService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private StageApprovalRepository stageApprovalRepository;
    @Autowired
    private StageBlockRecordRepository stageBlockRecordRepository;
    @Autowired
    private TestReportIngestRepository testReportIngestRepository;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private GenerationTaskRepository generationTaskRepository;

    /** 判断"我的这条是否在清单里"（按 P 码 + 需求 ID）。 */
    private boolean has(PatrolVO vo, String code, Long requirementId) {
        return vo.items().stream()
                .anyMatch(it -> code.equals(it.code()) && requirementId.equals(it.requirementId()));
    }

    private PatrolItemVO find(PatrolVO vo, String code, Long requirementId) {
        return vo.items().stream()
                .filter(it -> code.equals(it.code()) && requirementId.equals(it.requirementId()))
                .findFirst().orElseThrow(() -> new AssertionError(
                        "清单里没有 " + code + " / 需求 " + requirementId));
    }

    // ==================== P1 ====================

    @Test
    @DisplayName("P1：已等 3 天（> 阈值 2）命中；已等 1 天不命中")
    void p1ClaimTimeout() {
        Instant now = Instant.now();
        Requirement stale = requirement("R-P1-OLD", RequirementStatus.SPEC_PENDING_REVIEW);
        Requirement fresh = requirement("R-P1-NEW", RequirementStatus.SPEC_PENDING_REVIEW);
        claim(stale.getId(), ClaimStatus.WAIT_APPROVE, now.minus(Duration.ofDays(3)), null);
        claim(fresh.getId(), ClaimStatus.WAIT_APPROVE, now.minus(Duration.ofDays(1)), null);

        PatrolVO vo = patrolService.patrol(now);
        assertTrue(has(vo, "P1", stale.getId()), "等了 3 天必须报");
        assertFalse(has(vo, "P1", fresh.getId()),
                "等了 1 天不能报：阈值是「超过 2 天」，误报会让人关掉巡检");

        PatrolItemVO item = find(vo, "P1", stale.getId());
        assertTrue(item.title().contains("R-P1-OLD"), "标题必须带需求编号，否则用户不知道是哪条");
        assertEquals("阈值 2 天", item.thresholdText(), "必须说明凭什么被挑出来");
        assertNotNull(item.waitedText());
    }

    // ==================== P2 ====================

    @Test
    @DisplayName("P2：报告待确认且无回执 → 命中且写「未收到可绑定报告」；有可用回执 → 不命中")
    void p2ReportMissing() {
        Instant now = Instant.now();
        Requirement missing = requirement("R-P2-NONE", RequirementStatus.REPORT_PENDING_CONFIRM);
        Requirement ok = requirement("R-P2-OK", RequirementStatus.REPORT_PENDING_CONFIRM);
        ingest(ok.getId(), TestReportIngest.ReceiptState.PASS, TestReportIngest.Ownership.VERIFIED);

        PatrolVO vo = patrolService.patrol(now);
        assertTrue(has(vo, "P2", missing.getId()));
        assertFalse(has(vo, "P2", ok.getId()), "有成立且归属已校验的报告 → 不报");

        PatrolItemVO item = find(vo, "P2", missing.getId());
        assertTrue(item.title().contains("未收到可绑定报告"),
                "P2 禁止写成「测试失败」：缺报告 ≠ 没通过（PRD §5.3）");
        assertEquals(1L, item.extra().get("noReport"), "两个子计数必须进 extra，处置路径不同");
        assertEquals(0L, item.extra().get("notVerified"));
        assertNull(item.waitedMillis(), "P2 没有时间锚，waitedMillis 必须是 null 而不是 0");
    }

    // ==================== P3 ====================

    @Test
    @DisplayName("P3：阻断 4 天未处置 → 命中；刚阻断 / 已处置 → 都不命中（判据 4 三条）")
    void p3BlockStalled() {
        Instant now = Instant.now();
        Requirement stale = requirement("R-P3-OLD", RequirementStatus.BLOCKED);
        Requirement fresh = requirement("R-P3-NEW", RequirementStatus.BLOCKED);
        Requirement handled = requirement("R-P3-DONE", RequirementStatus.BLOCKED);

        block(stale.getId(), null, now.minus(Duration.ofDays(4)));
        block(fresh.getId(), null, now);                       // 刚阻断，不该报
        block(handled.getId(), com.bank.aird.enums.BlockActionEnum.RETRY, now.minus(Duration.ofDays(4)));

        PatrolVO vo = patrolService.patrol(now);
        assertTrue(has(vo, "P3", stale.getId()), "阻断 4 天 > 阈值 3 天，必须报");
        assertFalse(has(vo, "P3", fresh.getId()), "刚阻断不该报警——否则每次阻断都会立刻弹一条");
        assertFalse(has(vo, "P3", handled.getId()), "已处置（action 非空）不该报");
    }

    // ==================== P4 ====================

    @Test
    @DisplayName("P4：卡在确认阶段 4 天 → 命中；卡了 1 天 → 不命中（阈值 3 天）")
    void p4GateStalled() {
        Instant now = Instant.now();
        Requirement stale = requirement("R-P4-OLD", RequirementStatus.SPEC_PENDING_REVIEW);
        Requirement fresh = requirement("R-P4-NEW", RequirementStatus.SPEC_PENDING_REVIEW);
        hop(stale.getId(), "SPEC_PENDING_REVIEW", now.minus(Duration.ofDays(4)));
        hop(fresh.getId(), "SPEC_PENDING_REVIEW", now.minus(Duration.ofDays(1)));

        PatrolVO vo = patrolService.patrol(now);
        assertTrue(has(vo, "P4", stale.getId()));
        assertFalse(has(vo, "P4", fresh.getId()));

        PatrolItemVO item = find(vo, "P4", stale.getId());
        assertEquals(List.of(RoleEnum.DEVELOPER.name()), item.targetRoles(),
                "P4 的责任角色是「该卡点的确认角色」：③需规评审由 DEVELOPER 确认");
        assertEquals("SPEC_REVIEW", item.stage(), "前端据此显示阶段标签");
    }

    // ==================== P5 ====================

    @Test
    @DisplayName("P5：达上限 2 天未响应 → 命中；已响应 / 未到阈值 → 不命中")
    void p5EscalationUnresponded() {
        Instant now = Instant.now();
        Requirement stale = requirement("R-P5-OLD", RequirementStatus.SPEC_PENDING_REVIEW);
        Requirement responded = requirement("R-P5-ACK", RequirementStatus.SPEC_PENDING_REVIEW);
        Requirement fresh = requirement("R-P5-NEW", RequirementStatus.SPEC_PENDING_REVIEW);

        escalated(stale.getId(), now.minus(Duration.ofDays(2)), null);
        escalated(responded.getId(), now.minus(Duration.ofDays(2)), now.minus(Duration.ofDays(1)));
        escalated(fresh.getId(), now, null);

        PatrolVO vo = patrolService.patrol(now);
        assertTrue(has(vo, "P5", stale.getId()));
        assertFalse(has(vo, "P5", responded.getId()), "已经人工响应过 → 不再报");
        assertFalse(has(vo, "P5", fresh.getId()), "刚发生 → 未到阈值 1 天");
    }

    // ==================== P6 ====================

    @Test
    @DisplayName("P6：RUNNING 40 分钟 → 命中；RUNNING 5 分钟 → 不命中（阈值 30 分钟）")
    void p6GenerationStuck() {
        Instant now = Instant.now();
        Requirement stuck = requirement("R-P6-OLD", RequirementStatus.SPEC_GENERATING);
        Requirement running = requirement("R-P6-NEW", RequirementStatus.SPEC_GENERATING);
        generationTask(stuck.getId(), now.minus(Duration.ofMinutes(40)));
        generationTask(running.getId(), now.minus(Duration.ofMinutes(5)));

        PatrolVO vo = patrolService.patrol(now);
        assertTrue(has(vo, "P6", stuck.getId()));
        assertFalse(has(vo, "P6", running.getId()),
                "5 分钟的正常任务不能报：阈值必须大于启动回收阈值，否则重启瞬间全是误报");

        PatrolItemVO item = find(vo, "P6", stuck.getId());
        assertNotNull(item.extra().get("generationTaskId"), "P6 必须给出任务 ID，否则无法定位");
        assertTrue(item.title().contains("40 分钟"), "实际：" + item.title());
    }

    // ==================== P7 ====================

    @Test
    @DisplayName("P7：认领异常 → 命中且 targetRoles 含平台管理员")
    void p7ClaimException() {
        Instant now = Instant.now();
        Requirement broken = requirement("R-P7", RequirementStatus.SPEC_APPROVED);
        claim(broken.getId(), ClaimStatus.CLAIM_EXCEPTION, now.minus(Duration.ofHours(1)), null);

        PatrolVO vo = patrolService.patrol(now);
        assertTrue(has(vo, "P7", broken.getId()));
        assertTrue(find(vo, "P7", broken.getId()).targetRoles()
                        .contains(RoleEnum.PLATFORM_ADMIN.name()),
                "认领异常可能要排查身份/凭据，平台管理员必须在责任角色里");
    }

    // ==================== 契约与只读 ====================

    @Test
    @DisplayName("判据3：7 条生效阈值齐全；P1 crossCheck 指向 app.claim.remind-days(2)；P2/P7 的 configKey 为 null")
    void effectiveThresholds() {
        PatrolVO vo = patrolService.patrol(Instant.now());
        assertEquals(7, vo.effectiveThresholds().size(), "P1..P7 各一条，少一条页面就少一行口径");
        for (ThresholdVO t : vo.effectiveThresholds()) {
            assertTrue(t.label() != null && !t.label().isBlank(), t.code() + " 必须有中文名");
            if (t.configKey() != null) {
                assertTrue(t.configKey().startsWith("app."),
                        t.code() + " 的 configKey 必须是真配置键（app.*），实为 " + t.configKey());
                assertTrue(t.unit() != null && !t.unit().isBlank(),
                        t.code() + " 有配置键就必须有单位");
                assertNull(t.configKeyNote(), t.code() + " 有键时不该再给说明");
            } else {
                // 状态类判据：configKey==null 是**可判的事实**，说明走 configKeyNote
                assertNotNull(t.configKeyNote(), t.code() + " 没有配置键时必须给出说明");
                assertNull(t.unit(),
                        t.code() + " 无阈值 → unit 必须是 null；「—」是渲染结果，不该进数据");
                assertEquals(0L, t.value());
            }
        }
        ThresholdVO p1 = vo.effectiveThresholds().get(0);
        assertEquals("P1", p1.code());
        assertEquals("app.claim.remind-days", p1.crossCheckKey(),
                "P1 与催办阈值耦合，页面要能显示对齐值");
        assertEquals(2L, p1.crossCheckValue(), "默认 2；读的是 ClaimConfig 实际生效值");

        List<ThresholdVO> stateOnly = vo.effectiveThresholds().stream()
                .filter(t -> "P2".equals(t.code()) || "P7".equals(t.code())).toList();
        assertEquals(2, stateOnly.size());
        assertTrue(stateOnly.stream().allMatch(t -> t.configKey() == null),
                "P2/P7 没有可调阈值：configKey 必须是 null，不能塞一句中文进这个字段");
    }

    @Test
    @DisplayName("判据3：readOnlyNotice 含「不代为提交」；summary.byCode 七类齐全")
    void readOnlyNoticeAndSummary() {
        PatrolVO vo = patrolService.patrol(Instant.now());
        assertTrue(vo.readOnlyNotice().contains("不代为提交"),
                "这句承诺必须由服务端下发：只报不处置是本轮铁律");
        assertEquals(7, vo.summary().byCode().size(), "七类都要出现（没命中也给 0，前端不用判空）");
        assertEquals(vo.items().size(), vo.summary().total());
    }

    @Test
    @DisplayName("判据5：巡检不写库 —— 五张表 COUNT 前后不变（AC9 服务端半边）")
    void patrolDoesNotWriteAnything() {
        Instant now = Instant.now();
        long req = requirementRepository.count();
        long appr = stageApprovalRepository.count();
        long code = codeGenTaskRepository.count();
        long blocks = stageBlockRecordRepository.count();
        long audits = auditLogRepository.count();

        patrolService.patrol(now);

        assertEquals(req, requirementRepository.count(), "巡检不得新增/修改需求");
        assertEquals(appr, stageApprovalRepository.count(), "巡检不得替用户确认或打回");
        assertEquals(code, codeGenTaskRepository.count(), "巡检不得改变认领状态");
        assertEquals(blocks, stageBlockRecordRepository.count(), "巡检不得放行/处置阻断");
        assertEquals(audits, auditLogRepository.count(), "巡检不得写审计（它不是业务动作）");
    }

    // ==================== 造数 ====================

    private Requirement requirement(String code, RequirementStatus status) {
        Requirement req = new Requirement();
        req.setId(ID_SEQ.incrementAndGet());
        req.setCode(code);
        req.setTitle("需求-" + code);
        req.setStatus(status);
        req.setArchived(false);
        req.setCreatedAt(Instant.now().minus(Duration.ofDays(30)));
        req.setUpdatedAt(Instant.now().minus(Duration.ofDays(30)));
        return requirementRepository.save(req);
    }

    private void claim(Long requirementId, ClaimStatus status, Instant waitingSince, Instant approvedAt) {
        CodeGenTask task = new CodeGenTask();
        task.setId(ID_SEQ.incrementAndGet());
        task.setRequirementId(requirementId);
        task.setClaimStatus(status);
        task.setApproveWaitingSince(waitingSince);
        task.setApprovedAt(approvedAt);
        task.setLeaderId(88L);
        codeGenTaskRepository.save(task);
    }

    private void block(Long requirementId, com.bank.aird.enums.BlockActionEnum action, Instant createdAt) {
        StageBlockRecord row = new StageBlockRecord();
        row.setId(ID_SEQ.incrementAndGet());
        row.setRequirementId(requirementId);
        row.setStage(MergedStageEnum.CODE_GEN_REVIEW);
        row.setAction(action);
        row.setCreatedAt(createdAt);
        stageBlockRecordRepository.save(row);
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

    private void escalated(Long requirementId, Instant operateTime, Instant respondedAt) {
        StageApproval row = new StageApproval();
        row.setId(ID_SEQ.incrementAndGet());
        row.setRequirementId(requirementId);
        row.setStage("SPEC_REVIEW");
        row.setAction(StageAction.REJECT);
        row.setOperateTime(operateTime);
        row.setEscalationLevel(EscalationLevel.FORCED_MANUAL);
        row.setRespondedAt(respondedAt);
        stageApprovalRepository.save(row);
    }

    private void generationTask(Long requirementId, Instant startedAt) {
        GenerationTask task = new GenerationTask();
        task.setId(ID_SEQ.incrementAndGet());
        task.setRequirementId(requirementId);
        task.setStage(MergedStageEnum.SPEC_GENERATE);
        task.setTriggerType(GenerationTrigger.MANUAL_RETRY);
        task.setState(GenerationState.RUNNING);
        task.setStartedAt(startedAt);
        task.setCreatedAt(startedAt);
        generationTaskRepository.save(task);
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
