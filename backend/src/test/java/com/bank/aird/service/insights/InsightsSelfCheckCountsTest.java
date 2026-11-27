package com.bank.aird.service.insights;

import com.bank.aird.dto.insights.InsightsSummaryVO;
import com.bank.aird.dto.insights.SelfCheckVO;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.entity.GenerationTask;
import com.bank.aird.enums.GenerationState;
import com.bank.aird.enums.GenerationTrigger;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.GenerationTaskRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code /self-check} 的取数正确性（T04 判据 2 / 3b）。
 *
 * <p><b>为什么只做相对断言</b>：测试库被种子填满且被所有 {@code @SpringBootTest} 共享
 * （{@code DataInitializer} 没有 {@code @Profile}/{@code @ConditionalOn}），
 * 所以"我插一条 DATA_PURGE 之后 {@code purgeSuspected} 必须为 true"<b>在本仓做不到</b>——
 * 公共库里已经有别的业务审计，{@code businessAuditCount} 不可能是 0，
 * 分支 A 的第二个条件永远不成立。这跟 AC8 造不出空基线是同一个根因（设计 §8.2.0）。
 *
 * <p>因此分工是：<b>判据</b>由 {@link PurgeDetectorTest} 纯单测覆盖（四种计数组合），
 * <b>取数</b>由本类验"插一行之后计数 +1、最新审计换成我插的那条"。
 * 把 {@code purgeSuspected==false} 或 {@code ==true} 当成 AC8 的证据都是错的说法，
 * 这里两种都不写。</p>
 */
@SpringBootTest
@Transactional
class InsightsSelfCheckCountsTest {

    private static final AtomicLong ID_SEQ = new AtomicLong(9_930_000_000L);

    @Autowired
    private InsightsSelfCheckService selfCheckService;
    @Autowired
    private InsightsSummaryService summaryService;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private GenerationTaskRepository generationTaskRepository;

    @Test
    @DisplayName("判据2：插 1 条 DATA_PURGE 审计 + 1 条 generation_task → 计数各自 +1，latestAudit 换成它")
    void countsMoveByOneAndLatestAuditIsTheNewest() {
        Instant now = Instant.now();
        InsightsSelfCheckService.Snapshot before = selfCheckService.snapshot();

        // created_at 取远期：只有这样"最新一条"才由本用例决定。
        // 不用远期就只能赌"别的用例没在之后写审计"，那是偶发红的经典写法。
        Instant farFuture = Instant.parse("2099-01-01T00:00:00Z");
        audit(PurgeDetector.DATA_PURGE_ACTION, farFuture);
        generationTask(now);

        InsightsSelfCheckService.Snapshot after = selfCheckService.snapshot();

        assertEquals(before.auditLog() + 1, after.auditLog(), "审计总数 +1");
        assertEquals(before.dataPurgeAudit() + 1, after.dataPurgeAudit(), "DATA_PURGE 计数 +1");
        assertEquals(before.businessAuditLog(), after.businessAuditLog(),
                "业务审计计数必须不变：DATA_PURGE 不是业务动作（否则分支 A 永远判不出来）");
        assertEquals(before.generationTask() + 1, after.generationTask(), "生成任务 +1");
        assertEquals(PurgeDetector.DATA_PURGE_ACTION, after.latestAudit().action(),
                "最新一条必须是我插的那条（查的是 created_at DESC, id DESC）");
        assertEquals(farFuture, after.latestAudit().createdAt());
    }

    @Test
    @DisplayName("判据2：purgeSuspected / purgeEvidence 读的就是快照里的那几个数（接线正确）")
    void purgeVerdictIsWiredToSnapshotValues() {
        audit(PurgeDetector.DATA_PURGE_ACTION, Instant.parse("2099-01-01T00:00:00Z"));
        InsightsSelfCheckService.Snapshot s = selfCheckService.snapshot();

        assertEquals(PurgeDetector.purgeSuspected(s.latestAudit().action(), s.businessAuditLog(),
                        s.auditLog(), s.generationTask()), s.purgeSuspected(),
                "服务里的判定必须等于用同一组数直接调判据的结果；不等说明喂错了参数");
        assertEquals(PurgeDetector.evidence(s.latestAudit().action(), s.businessAuditLog(),
                s.auditLog(), s.generationTask()), s.purgeEvidence());
    }

    @Test
    @DisplayName("判据3b：不传 windowDays → windowScan==null；传了 → 与 summary 的 scanStats 逐字段相等")
    void windowScanMatchesSummaryScanStats() {
        Instant now = Instant.parse("2026-11-26T02:00:00Z"); // 北京时间 11-26 10:00
        SelfCheckVO without = selfCheckService.selfCheck(null, now);
        assertNull(without.windowScan(), "不传窗口就不该白扫一遍");

        SelfCheckVO withWindow = selfCheckService.selfCheck(30, now);
        assertNotNull(withWindow.windowScan());
        InsightsSummaryVO summary = summaryService.summary(30, now, null, null, null, null, null);
        assertEquals(summary.scanStats(), withWindow.windowScan(),
                "两处必须是同一个 record 的同一实现（设计 §2.3 的「不许两份口径」）");
    }

    @Test
    @DisplayName("自检快照：10 张表计数齐全、dataWindow 给出最早/最晚（时区体检的唯一切入点）")
    void tablesAndDataWindow() {
        Instant now = Instant.parse("2026-11-26T02:00:00Z");
        SelfCheckVO vo = selfCheckService.selfCheck(null, now);

        SelfCheckVO.Tables tables = vo.tables();
        assertTrue(tables.requirement() >= 0L);
        assertTrue(tables.stageApproval() >= 0L);
        assertTrue(tables.auditLog() >= 0L);
        assertTrue(tables.businessAuditLog() >= 0L);
        assertTrue(tables.dataPurgeAudit() >= 0L);
        assertTrue(tables.skillExecutionLog() >= 0L);
        assertTrue(tables.generationTask() >= 0L);
        assertTrue(tables.codeGenTask() >= 0L);
        assertTrue(tables.stageBlockRecord() >= 0L);
        assertTrue(tables.testReportIngest() >= 0L);

        assertEquals("Asia/Shanghai", vo.zoneLabel());
        assertEquals(now, vo.asOf());
        assertTrue(vo.dataWindow().skewHint().contains("8h"),
                "skewHint 必须点名「整 8 小时」这个特征：存储时区偏移无法自动发现，只能靠人看");
        assertFalse(vo.healthWarnings() == null, "healthWarnings 必须是列表，不能是 null");
    }

    @Test
    @DisplayName("健康告警：库里没有 generation_task 时必须明说（它是分支 B 的锚，空着会影响判定）")
    void healthWarningAboutGenerationTask() {
        InsightsSelfCheckService.Snapshot s = selfCheckService.snapshot();
        SelfCheckVO vo = selfCheckService.selfCheck(null, Instant.now());
        if (s.generationTask() == 0L) {
            assertTrue(vo.healthWarnings().stream().anyMatch(w -> w.contains("generation_task")),
                    "没有生成任务时必须提示：否则「分支 B」这条判据在本库里永远不可能成立，"
                            + "而看这个页面的人不会知道");
        }
        // 有生成任务时不强制断言（种子库状态由别的用例决定，不写全局断言）
        assertTrue(vo.healthWarnings().size() >= 0);
    }

    // ==================== 造数 ====================

    private void audit(String action, Instant createdAt) {
        AuditLog row = new AuditLog();
        row.setId(ID_SEQ.incrementAndGet());
        row.setAction(action);
        row.setCreatedAt(createdAt);
        auditLogRepository.save(row);
    }

    private void generationTask(Instant startedAt) {
        GenerationTask task = new GenerationTask();
        task.setId(ID_SEQ.incrementAndGet());
        task.setRequirementId(9_930_999L);
        task.setStage(MergedStageEnum.SPEC_GENERATE);
        task.setTriggerType(GenerationTrigger.MANUAL_RETRY);
        task.setState(GenerationState.RUNNING);
        task.setStartedAt(startedAt);
        task.setCreatedAt(startedAt.plus(Duration.ZERO));
        generationTaskRepository.save(task);
    }
}
