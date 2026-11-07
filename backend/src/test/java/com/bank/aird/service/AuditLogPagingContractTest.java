package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.Constants;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.audit.AuditLogVO;
import com.bank.aird.dto.repo.PageVO;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.repository.AuditLogRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审计分页/导出契约自动化（阶段 4 补 P2 债：此前只有手工证据）。
 *
 * <p>对应方案 §5.1 契约与阶段 3 复核报告「两条遗留风险」中的第一条：</p>
 * <ol>
 *   <li>{@code page/size} 钳制：{@code page<1 → 1}、{@code size} 归一到 1..{@value Constants#AUDIT_PAGE_MAX_SIZE}，越界不报错；</li>
 *   <li>排序稳定：{@code createdAt DESC, id DESC}，跨页不重复、不丢行，相同时间按 id 兜底排序；</li>
 *   <li>{@code requirementId} 过滤只返回该需求；需求不存在/为空 → 空页（不 404）；</li>
 *   <li>导出超限 {@code 400}（上限 {@value Constants#AUDIT_EXPORT_MAX_ROWS}），未超限返回 JSON 数组。</li>
 * </ol>
 *
 * <p>为什么用「小上限」验证导出：真塞 5 万行会让单测跑几十秒且占内存，{@code exportJson(req, maxRows)}
 * 的上限是入参，用 {@code maxRows=5} 即可等价覆盖「先取 maxRows+1 行探测、超限即 400」的分支；
 * 生产常量再由 {@link #exportCapConstantIs50k()} 单独钉住。</p>
 */
@SpringBootTest
@Transactional
class AuditLogPagingContractTest {

    @Autowired
    private AuditLogService auditLogService;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private IdGenerator idGenerator;

    /** 每个用例独占一个需求 ID，避免与演示数据/其它用例的审计行串味。 */
    private Long newRequirementId() {
        return idGenerator.nextId();
    }

    /** 插入 count 行，createdAt 逐行递减 1 秒（彼此不同），返回按插入顺序的 id。 */
    private List<Long> insertRows(Long requirementId, int count) {
        Instant base = Instant.now();
        List<Long> ids = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            AuditLog row = new AuditLog();
            row.setId(idGenerator.nextId());
            row.setRequirementId(requirementId);
            row.setActorName("contract-test");
            row.setAction("CONTRACT_TEST");
            row.setCreatedAt(base.minusSeconds(i));
            auditLogRepository.save(row);
            ids.add(row.getId());
        }
        return ids;
    }

    // ---------- 1. page / size 钳制 ----------

    @Test
    void pageAndSizeAreClampedToContract() {
        Long requirementId = newRequirementId();
        insertRows(requirementId, 28);

        PageVO<AuditLogVO> oversized = auditLogService.page(0, 500, requirementId);
        assertEquals(1, oversized.page(), "page=0 应归一为 1");
        assertEquals(Constants.AUDIT_PAGE_MAX_SIZE, oversized.size(),
                "size=500 应钳制为上限 " + Constants.AUDIT_PAGE_MAX_SIZE);
        assertEquals(28L, oversized.total(), "total 必须是全量计数，不受分页/钳制影响");
        assertEquals(28, oversized.records().size(), "28 行小于上限，单页应全部返回");
        assertTrue(oversized.records().size() <= oversized.size(), "单页行数不得超过归一后的 size");

        PageVO<AuditLogVO> weird = auditLogService.page(-3, 0, requirementId);
        assertEquals(1, weird.page(), "负数 page 应归一为 1");
        assertEquals(1, weird.size(), "size=0 应归一为 1（不报错、不返回空页）");
        assertEquals(28L, weird.total());
        assertEquals(1, weird.records().size());

        PageVO<AuditLogVO> defaults = auditLogService.page(1, Constants.AUDIT_PAGE_DEFAULT_SIZE, requirementId);
        assertEquals(Constants.AUDIT_PAGE_DEFAULT_SIZE, defaults.size());
        assertEquals(Constants.AUDIT_PAGE_DEFAULT_SIZE, defaults.records().size());
    }

    // ---------- 2. 排序稳定：不重复、不丢行、tie-break 用 id ----------

    @Test
    void pagingIsStableAndDoesNotDuplicateAcrossPages() {
        Long requirementId = newRequirementId();
        insertRows(requirementId, 28);

        List<AuditLogVO> collected = new ArrayList<>();
        for (int p = 1; p <= 3; p++) {
            PageVO<AuditLogVO> page = auditLogService.page(p, 10, requirementId);
            collected.addAll(page.records());
        }

        assertEquals(28, collected.size(), "三页（10+10+10）应覆盖全部 28 行，不丢行");
        Set<Long> ids = new HashSet<>();
        for (AuditLogVO vo : collected) {
            assertTrue(ids.add(vo.id()), "跨页出现重复行：" + vo.id());
        }
        for (int i = 1; i < collected.size(); i++) {
            Instant prev = collected.get(i - 1).createdAt();
            Instant cur = collected.get(i).createdAt();
            assertFalse(cur.isAfter(prev), "必须按 createdAt 降序，第 " + i + " 行乱序");
        }
    }

    @Test
    void sameCreatedAtFallsBackToIdDescending() {
        Long requirementId = newRequirementId();
        Instant sameMoment = Instant.now();
        List<Long> inserted = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            AuditLog row = new AuditLog();
            row.setId(idGenerator.nextId());
            row.setRequirementId(requirementId);
            row.setActorName("contract-test");
            row.setAction("CONTRACT_TEST");
            row.setCreatedAt(sameMoment);
            auditLogRepository.save(row);
            inserted.add(row.getId());
        }

        List<Long> got = auditLogService.page(1, 10, requirementId).records().stream().map(AuditLogVO::id).toList();
        List<Long> expected = new ArrayList<>(inserted);
        expected.sort((a, b) -> Long.compare(b, a));
        assertEquals(expected, got, "createdAt 相同时必须按 id 降序，否则翻页会抖");
    }

    // ---------- 3. requirementId 过滤 / 不存在的需求 ----------

    @Test
    void requirementFilterReturnsOnlyThatRequirementAndEmptyPageForUnknown() {
        Long reqA = newRequirementId();
        Long reqB = newRequirementId();
        insertRows(reqA, 3);
        insertRows(reqB, 2);

        PageVO<AuditLogVO> pageA = auditLogService.page(1, 20, reqA);
        assertEquals(3L, pageA.total(), "按需求过滤的 total 只算该需求");
        assertTrue(pageA.records().stream().allMatch(vo -> reqA.equals(vo.requirementId())),
                "过滤结果混入了其它需求的审计行");

        Long unknown = newRequirementId();
        PageVO<AuditLogVO> empty = auditLogService.page(1, 20, unknown);
        assertEquals(0L, empty.total(), "需求不存在应返回空页而非 404");
        assertTrue(empty.records().isEmpty());
        assertEquals(1, empty.page());
        assertEquals(20, empty.size(), "空页也要回显归一后的 page/size，前端才能稳定渲染");
    }

    // ---------- 4. 导出封顶 ----------

    @Test
    void exportRejectsOverLimitWith400() {
        Long requirementId = newRequirementId();
        insertRows(requirementId, 6);

        BusinessException over = assertThrows(BusinessException.class,
                () -> auditLogService.exportJson(requirementId, 5),
                "超过 maxRows 必须拒绝，否则又会变成全量导出");
        assertEquals(400, over.getCode(), "超限应为 400（可指导用户按需求筛选），实际消息：" + over.getMessage());
        assertTrue(over.getMessage().contains("导出上限"), "文案要说明上限：" + over.getMessage());
        assertTrue(over.getMessage().contains("按需求筛选"), "文案要给出下一步动作：" + over.getMessage());

        String ok = auditLogService.exportJson(requirementId, 6);
        assertNotNull(ok);
        assertTrue(ok.startsWith("["), "未超限时返回 JSON 数组，实际开头：" + ok.substring(0, Math.min(20, ok.length())));
    }

    @Test
    void exportCapConstantIs50k() {
        assertEquals(50000, Constants.AUDIT_EXPORT_MAX_ROWS, "导出上限口径变更须同步方案与验收用例");
    }

    // ---------- 5. 阶段标签服务端解析（前端不再维护映射） ----------

    @Test
    void stageLabelsAreResolvedServerSide() {
        Long requirementId = newRequirementId();
        Instant base = Instant.now();

        // (a) 普通动作 → 按 RequirementStatus 解析
        AuditLog normal = new AuditLog();
        normal.setId(idGenerator.nextId());
        normal.setRequirementId(requirementId);
        normal.setAction("STAGE_APPROVE");
        normal.setStageFrom("PENDING_REVIEW");
        normal.setStageTo("COMPLETED");
        normal.setCreatedAt(base);
        auditLogRepository.save(normal);

        // (b) CODEGEN_* 动作 → 先按 CodeGenStatus 解析（REVIEWING 同时也不是 RequirementStatus 名）
        AuditLog codegen = new AuditLog();
        codegen.setId(idGenerator.nextId());
        codegen.setRequirementId(requirementId);
        codegen.setAction("CODEGEN_TASK_PUSH");
        codegen.setStageFrom("REVIEWING");
        codegen.setStageTo("CLAIMED");
        codegen.setCreatedAt(base.minusSeconds(1));
        auditLogRepository.save(codegen);

        // (c) 未知值 → 两个 label 都 null（前端显示原始值，不 500）
        AuditLog unknown = new AuditLog();
        unknown.setId(idGenerator.nextId());
        unknown.setRequirementId(requirementId);
        unknown.setAction("STAGE_APPROVE");
        unknown.setStageFrom("NOT_A_REAL_STATUS");
        unknown.setCreatedAt(base.minusSeconds(2));
        auditLogRepository.save(unknown);

        List<AuditLogVO> rows = auditLogService.page(1, 10, requirementId).records();

        AuditLogVO a = rows.stream().filter(r -> r.id().equals(normal.getId())).findFirst().orElseThrow();
        assertEquals("需求待评审", a.stageFromLabel(), "RequirementStatus 名应解析为中文标签");
        assertEquals("已完成", a.stageToLabel());

        AuditLogVO b = rows.stream().filter(r -> r.id().equals(codegen.getId())).findFirst().orElseThrow();
        assertEquals("代码评审中", b.stageFromLabel(), "CODEGEN_* 动作应按 CodeGenStatus 解析");
        assertEquals("已认领", b.stageToLabel());

        AuditLogVO c = rows.stream().filter(r -> r.id().equals(unknown.getId())).findFirst().orElseThrow();
        assertEquals(null, c.stageFromLabel(), "未知阶段值必须回落 null，不得抛异常");
        assertEquals(null, c.stageToLabel(), "stageTo 为空时 label 也必须为 null");
    }

    // ---------- 6. 每条记录字段齐全（前端列渲染依赖） ----------

    @Test
    void recordsCarryAllFields() {
        Long requirementId = newRequirementId();
        AuditLog row = new AuditLog();
        row.setId(idGenerator.nextId());
        row.setRequirementId(requirementId);
        row.setActorId(123456789L);
        row.setActorName("张三");
        row.setAction("STAGE_APPROVE");
        row.setStageFrom("PENDING_REVIEW");
        row.setStageTo("SPEC_PENDING_REVIEW");
        row.setDetailJson("{\"k\":\"v\"}");
        row.setCreatedAt(Instant.now());
        auditLogRepository.save(row);

        AuditLogVO vo = auditLogService.page(1, 5, requirementId).records().get(0);
        assertEquals(row.getId(), vo.id());
        assertEquals(requirementId, vo.requirementId());
        assertEquals(123456789L, vo.actorId());
        assertEquals("张三", vo.actorName());
        assertEquals("STAGE_APPROVE", vo.action());
        assertEquals("PENDING_REVIEW", vo.stageFrom());
        assertEquals("SPEC_PENDING_REVIEW", vo.stageTo());
        assertEquals("{\"k\":\"v\"}", vo.detailJson(), "detailJson 原样保留（兼容既有消费者）");
        assertNotNull(vo.createdAt(), "createdAt 必须返回，前端时间列依赖");
    }
}
