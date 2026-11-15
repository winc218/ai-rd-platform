package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.audit.AuditLogVO;
import com.bank.aird.dto.repo.PageVO;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.RequirementRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * v1.1 A3 审计检索契约（PROGRESS §9.4 的后端判据）。
 *
 * <p>覆盖：需求关键字（编号 / 标题模糊 / 纯数字 ID 精确）、动作过滤、时间窗边界、
 * 需求编号+标题批量补齐（系统级记录为 null）、{@code from > to} → 400、
 * 旧签名行为不变、钳制在有筛选时同样生效。</p>
 *
 * <p>时间边界口径：服务端对 {@code from} / {@code to} 都是闭区间（{@code >=} / {@code <=}）；
 * 「结束日次日 00:00 不含」由调用方把 {@code to} 传成次日零点实现（见 §9.4），所以这里断言
 * 边界值本身命中、越界 1 秒不命中。</p>
 */
@SpringBootTest
@Transactional
class AuditLogSearchContractTest {

    @Autowired
    private AuditLogService auditLogService;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Requirement requirement(String code, String title) {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode(code);
        r.setTitle(title);
        r.setStatus(RequirementStatus.COMPLETED);
        r.setP0Unclosed(0);
        r.setP1Unclosed(0);
        r.setArchived(false);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    private AuditLog log(Long requirementId, String action, Instant createdAt) {
        AuditLog log = new AuditLog();
        log.setId(idGenerator.nextId());
        log.setRequirementId(requirementId);
        log.setActorId(1L);
        log.setActorName("契约测试");
        log.setAction(action);
        log.setCreatedAt(createdAt);
        return auditLogRepository.save(log);
    }

    // ---------- 1. 需求关键字三种写法 ----------

    @Test
    void requirementKeywordMatchesCodeTitleAndNumericId() {
        Requirement a = requirement("REQ-SEARCH-A", "搜索契约甲：贷款专用测试");
        Requirement b = requirement("REQ-SEARCH-B", "搜索契约乙：支付专用测试");
        Instant now = Instant.now();
        log(a.getId(), "STAGE_APPROVE", now);
        log(a.getId(), "STAGE_APPROVE", now.minusSeconds(60));
        log(b.getId(), "STAGE_APPROVE", now.minusSeconds(120));
        log(null, "SYSTEM_JOB", now.minusSeconds(180)); // 系统级

        // 编号精确
        PageVO<AuditLogVO> byCode = auditLogService.page(1, 20, null, "REQ-SEARCH-A", null, null, null);
        assertEquals(2L, byCode.total(), "编号精确应命中该需求的 2 条");
        assertTrue(byCode.records().stream().allMatch(v -> "REQ-SEARCH-A".equals(v.requirementCode())));

        // 标题模糊（两个需求都含「搜索契约」）
        PageVO<AuditLogVO> byTitle = auditLogService.page(1, 20, null, "搜索契约", null, null, null);
        assertEquals(3L, byTitle.total(), "标题模糊应命中两个需求共 3 条");

        // 纯数字 = 需求 ID 精确
        PageVO<AuditLogVO> byId = auditLogService.page(1, 20, null, String.valueOf(a.getId()), null, null, null);
        assertEquals(2L, byId.total(), "纯数字关键字应按需求 ID 精确命中");

        // 不存在 → 空页（不是全量）
        PageVO<AuditLogVO> missing = auditLogService.page(1, 20, null, "REQ-NOT-EXIST", null, null, null);
        assertEquals(0L, missing.total(), "关键字无命中必须返回空页，不能退化成全量");
        assertTrue(missing.records().isEmpty());
        assertEquals(1, missing.page());
        assertEquals(20, missing.size());
    }

    // ---------- 2. 动作过滤 ----------

    @Test
    void actionFilterNarrowsResult() {
        Requirement r = requirement("REQ-SEARCH-ACT", "动作过滤契约：审计动作");
        Instant now = Instant.now();
        log(r.getId(), "REPO_LINK_CONFIRM", now);
        log(r.getId(), "REPO_LINK_CONFIRM", now.minusSeconds(30));
        log(r.getId(), "STAGE_APPROVE", now.minusSeconds(60));

        PageVO<AuditLogVO> confirmOnly =
                auditLogService.page(1, 20, r.getId(), null, "REPO_LINK_CONFIRM", null, null);
        assertEquals(2L, confirmOnly.total());
        assertTrue(confirmOnly.records().stream().allMatch(v -> "REPO_LINK_CONFIRM".equals(v.action())),
                "动作过滤后不得混入其它动作");

        PageVO<AuditLogVO> blankAction =
                auditLogService.page(1, 20, r.getId(), null, "  ", null, null);
        assertEquals(3L, blankAction.total(), "空白动作应按未传处理（不过滤）");
    }

    // ---------- 3. 时间窗边界 ----------

    @Test
    void timeWindowIsInclusiveOnBothEnds() {
        Requirement r = requirement("REQ-SEARCH-TIME", "时间窗契约：边界包含");
        // H2 TIMESTAMP 是微秒精度，Instant.now() 带纳秒：不截断会让「等于边界」的行存成「早于边界」，
        // 从而被 >= 过滤掉（夹具精度问题，不是服务端语义问题）。
        Instant t0 = Instant.now().minus(Duration.ofHours(3)).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        Instant t1 = t0.plus(Duration.ofHours(1));
        Instant t2 = t0.plus(Duration.ofHours(2));
        log(r.getId(), "STAGE_APPROVE", t0);
        log(r.getId(), "STAGE_APPROVE", t1);
        log(r.getId(), "STAGE_APPROVE", t2);

        PageVO<AuditLogVO> window = auditLogService.page(1, 20, r.getId(), null, null, t1, t2);
        assertEquals(2L, window.total(), "from/to 都是闭区间：t1 与 t2 两条都应命中");

        PageVO<AuditLogVO> afterEnd =
                auditLogService.page(1, 20, r.getId(), null, null, t2.plusSeconds(1), null);
        assertEquals(0L, afterEnd.total(), "晚于窗口的记录不得命中");
    }

    @Test
    void reversedTimeWindowRejectedWith400() {
        Requirement r = requirement("REQ-SEARCH-TIME2", "时间窗契约：起止颠倒");
        Instant now = Instant.now();
        BusinessException e = assertThrows(BusinessException.class,
                () -> auditLogService.page(1, 20, r.getId(), null, null, now, now.minusSeconds(60)));
        assertEquals(400, e.getCode(), "from > to 必须 400，实际：" + e.getMessage());
        assertTrue(e.getMessage().contains("时间范围非法"), "文案要说明时间范围问题：" + e.getMessage());
    }

    // ---------- 4. 需求编号/标题补齐 ----------

    @Test
    void requirementCodeAndTitleAreEnrichedAndSystemRowsStayNull() {
        Requirement r = requirement("REQ-SEARCH-ENRICH", "补齐契约：需求信息");
        Instant now = Instant.now();
        log(r.getId(), "STAGE_APPROVE", now);
        AuditLog systemLog = log(null, "SYSTEM_JOB", now);

        List<AuditLogVO> rows = auditLogService.page(1, 20, null, "REQ-SEARCH-ENRICH", null, null, null).records();
        assertEquals(1, rows.size());
        assertEquals("REQ-SEARCH-ENRICH", rows.get(0).requirementCode());
        assertEquals("补齐契约：需求信息", rows.get(0).requirementTitle());

        // 系统级（requirementId=null）：code/title 必须为 null，前端据此显示「系统级」
        //
        // 【为什么按 action + 时间窗定位，而不是 page(1,100,null) 全局首页】
        // 全局页按 `created_at DESC, id DESC` 排，size 上限 100（Constants.AUDIT_PAGE_MAX_SIZE）。
        // 这里原写成「系统级行取 now-10s」，于是**近 10 秒内写入的任何审计行都排在它前面**：
        // 本机跑能过，CI 上红（2026-11-15 run 43690890498，863 条里唯一失败就是这一条）。
        // 全量套件在 CI 上跑得更快，同一秒写审计的用例更多，100 个名额被新行占满，这条被挤出首页。
        //
        // 这是**判据自身的顺序依赖**，不是产品缺陷：分页语义本来就允许某条记录不在第 1 页，
        // 用户翻页可见。所以改成按 action 精确定位（SYSTEM_JOB 数量极少），断言内容一个字没减。
        // 教训与 30 号文§6.3 那条同型：判据在哪儿跑，比判据断言什么更容易被忽略。
        Instant windowFrom = now.minus(Duration.ofMinutes(5));
        AuditLogVO sys = auditLogService
                .page(1, 100, null, null, "SYSTEM_JOB", windowFrom, null).records().stream()
                .filter(v -> v.id().equals(systemLog.getId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("系统级审计行未出现在 SYSTEM_JOB 查询结果中"));
        assertNull(sys.requirementId());
        assertNull(sys.requirementCode(), "系统级记录不得有需求编号");
        assertNull(sys.requirementTitle(), "系统级记录不得有需求标题");
    }

    // ---------- 5. 旧签名与钳制 ----------

    @Test
    void legacySignatureAndClampingStillHold() {
        Requirement r = requirement("REQ-SEARCH-LEGACY", "兼容契约：旧签名");
        Instant now = Instant.now();
        for (int i = 0; i < 5; i++) {
            log(r.getId(), "STAGE_APPROVE", now.minusSeconds(i));
        }
        PageVO<AuditLogVO> legacy = auditLogService.page(1, 20, r.getId());
        assertEquals(5L, legacy.total(), "旧签名（只按需求过滤）行为必须不变");

        PageVO<AuditLogVO> clamped =
                auditLogService.page(0, 500, null, "REQ-SEARCH-LEGACY", "STAGE_APPROVE", null, null);
        assertEquals(1, clamped.page(), "有筛选时 page 钳制同样生效");
        assertEquals(100, clamped.size(), "有筛选时 size 钳制同样生效");
        assertEquals(5L, clamped.total());
        assertNotNull(clamped.records().get(0).createdAt());
    }
}
