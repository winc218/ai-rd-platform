package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.system.PurgeRequest;
import com.bank.aird.entity.User;
import com.bank.aird.enums.PurgeDomainEnum;
import com.bank.aird.repository.AppMetaRepository;
import com.bank.aird.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 数据清除服务的不可回退口径。
 *
 * <p>核心断言：<b>范围不越界</b>（只删所选域）、<b>校验失败一行不删</b>（短语/密码/域）、
 * <b>编号重置与播种封锁</b>、<b>备份文件真实生成</b>、<b>保护表断言</b>、<b>admin 永不删除</b>、
 * <b>并发只放行一个</b>。</p>
 *
 * <p>除 {@link #concurrentPurgeAllowsExactlyOneWinner(Path)} 外，全部用例 {@code @Transactional}，
 * 测试结束整体回滚，不会污染共享内存库；备份文件写临时目录，由 JUnit {@link TempDir} 自动清理。</p>
 *
 * <p><b>并发用例为何必须 {@code @Transactional(propagation = NOT_SUPPORTED)}：</b>外层测试事务
 * 永远不提交，子线程用独立连接看不到未提交数据，既测不出「提交先于解锁」的可见性，也会撞上 H2 行锁
 * 等待。因此该用例自己开真实提交的事务，并在 {@code finally} 里做<b>快照还原</b>，把共享内存库恢复
 * 到用例执行前的状态（不污染同 JVM 内的其他用例）。</p>
 */
@SpringBootTest
@Transactional
class DataPurgeServiceTest {

    /** 并发用例专用明文密码：仅用于构造 cost=4 的廉价哈希，避免 BCrypt 抖动干扰并发时序。 */
    private static final String CONCURRENT_PASSWORD = "concurrent-purge-pwd";

    /** cost=4 的 BCrypt 哈希（约 2~5ms/次，cost=10 是 50~100ms，会让 6 线程错峰从而偶发全部成功）。 */
    private static final String CONCURRENT_HASH = new BCryptPasswordEncoder(4).encode(CONCURRENT_PASSWORD);

    @Autowired
    private DataPurgeService dataPurgeService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private AppMetaRepository appMetaRepository;

    /** 构造请求。 */
    private PurgeRequest request(List<String> domains, String phrase, String password, boolean backup) {
        PurgeRequest request = new PurgeRequest();
        request.setDomains(domains);
        request.setConfirmPhrase(phrase);
        request.setPassword(password);
        request.setBackup(backup);
        return request;
    }

    /** 当前登录管理员（密码 123456，由 DataInitializer 播种）。 */
    private User admin() {
        return userRepository.findByUsername("admin").orElseThrow(() -> new AssertionError("缺少演示管理员 admin"));
    }

    /** 单值计数。 */
    private long count(String sql) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }

    @Test
    @DisplayName("只勾选 AGILE：sprint 清空，requirement/users/template 行数不变")
    void purgeOnlyAgileDomainDoesNotTouchOthers() {
        long sprintBefore = count("SELECT COUNT(*) FROM sprint");
        long requirementBefore = count("SELECT COUNT(*) FROM requirement");
        long usersBefore = count("SELECT COUNT(*) FROM users");
        long templateBefore = count("SELECT COUNT(*) FROM template");
        long codeSeqBefore = count("SELECT COUNT(*) FROM code_sequence");
        assertTrue(sprintBefore > 0, "演示数据应包含迭代，才能验证清空效果");

        Map<String, Object> receipt = dataPurgeService.purge(
                request(List.of("AGILE"), DataPurgeService.CONFIRM_PHRASE, "123456", false),
                admin(), "127.0.0.1");

        assertEquals(0L, count("SELECT COUNT(*) FROM sprint"), "sprint 应被清空");
        assertEquals(requirementBefore, count("SELECT COUNT(*) FROM requirement"), "requirement 不得被删");
        assertEquals(usersBefore, count("SELECT COUNT(*) FROM users"), "users 不得被删");
        assertEquals(templateBefore, count("SELECT COUNT(*) FROM template"), "template 不得被删");
        assertEquals(codeSeqBefore, count("SELECT COUNT(*) FROM code_sequence"), "未勾选 REQUIREMENT 不得重置序列");
        assertTrue(((Number) receipt.get("totalDeleted")).longValue() > 0L);
        assertFalse(Boolean.TRUE.equals(receipt.get("sequenceReset")));
        assertFalse(Boolean.TRUE.equals(receipt.get("seedDisabled")));
        assertNull(receipt.get("backupPath"), "未开启备份时回执备份路径应为空");
    }

    @Test
    @DisplayName("确认短语错误：抛异常且数据一行没少")
    void wrongPhraseRejectedAndDataIntact() {
        long sprintBefore = count("SELECT COUNT(*) FROM sprint");

        BusinessException ex = assertThrows(BusinessException.class, () -> dataPurgeService.purge(
                request(List.of("AGILE"), "清除", "123456", false), admin(), "127.0.0.1"));
        assertEquals("确认短语不正确", ex.getMessage());
        assertEquals(sprintBefore, count("SELECT COUNT(*) FROM sprint"), "校验失败不得删除任何数据");
    }

    @Test
    @DisplayName("登录密码错误：抛异常且数据一行没少")
    void wrongPasswordRejectedAndDataIntact() {
        long sprintBefore = count("SELECT COUNT(*) FROM sprint");

        BusinessException ex = assertThrows(BusinessException.class, () -> dataPurgeService.purge(
                request(List.of("AGILE"), DataPurgeService.CONFIRM_PHRASE, "wrong-password", false),
                admin(), "127.0.0.1"));
        assertTrue(ex.getMessage().contains("密码"));
        assertEquals(sprintBefore, count("SELECT COUNT(*) FROM sprint"), "校验失败不得删除任何数据");
    }

    @Test
    @DisplayName("未知清理域 HACK：抛异常且数据一行没少")
    void unknownDomainRejectedAndDataIntact() {
        long sprintBefore = count("SELECT COUNT(*) FROM sprint");

        BusinessException ex = assertThrows(BusinessException.class, () -> dataPurgeService.purge(
                request(List.of("HACK"), DataPurgeService.CONFIRM_PHRASE, "123456", false),
                admin(), "127.0.0.1"));
        assertTrue(ex.getMessage().contains("未知的清理域"));
        assertEquals(sprintBefore, count("SELECT COUNT(*) FROM sprint"), "校验失败不得删除任何数据");
    }

    @Test
    @DisplayName("勾选 REQUIREMENT：code_sequence 清空且 demo.seed.disabled=true")
    void requirementPurgeResetsSequenceAndDisablesSeed() {
        assertTrue(count("SELECT COUNT(*) FROM code_sequence") > 0, "演示数据应包含编号序列");
        assertTrue(count("SELECT COUNT(*) FROM requirement") > 0, "演示数据应包含需求");

        Map<String, Object> receipt = dataPurgeService.purge(
                request(List.of("REQUIREMENT"), DataPurgeService.CONFIRM_PHRASE, "123456", false),
                admin(), "127.0.0.1");

        assertEquals(0L, count("SELECT COUNT(*) FROM code_sequence"), "编号序列应被清空");
        assertEquals(0L, count("SELECT COUNT(*) FROM requirement"), "需求应被清空");
        assertTrue(Boolean.TRUE.equals(receipt.get("sequenceReset")));
        assertTrue(Boolean.TRUE.equals(receipt.get("seedDisabled")));
        assertEquals("true", appMetaRepository.findByMetaKey(DataPurgeService.SEED_DISABLED_KEY)
                .orElseThrow(() -> new AssertionError("应写入 demo.seed.disabled"))
                .getMetaValue());
        // 保护表不受影响
        assertTrue(count("SELECT COUNT(*) FROM users") > 0, "users 必须保留");
        assertTrue(count("SELECT COUNT(*) FROM template") > 0, "template 必须保留");
    }

    @Test
    @DisplayName("backup=true：备份目录真实生成且每个 JSON 文件非空")
    void backupCreatesNonEmptyJsonFiles(@TempDir Path tempDir) throws IOException {
        DataPurgeService target = AopTestUtils.getTargetObject(dataPurgeService);
        ReflectionTestUtils.setField(target, "backupBaseDir", tempDir.toAbsolutePath().normalize());

        Map<String, Object> receipt = dataPurgeService.purge(
                request(List.of("AGILE"), DataPurgeService.CONFIRM_PHRASE, "123456", true),
                admin(), "127.0.0.1");

        Object backupPath = receipt.get("backupPath");
        assertNotNull(backupPath, "开启备份时回执必须包含备份路径");
        Path dir = Path.of(backupPath.toString());
        assertTrue(Files.isDirectory(dir), "备份目录应真实存在：" + dir);
        try (Stream<Path> files = Files.list(dir)) {
            List<Path> jsonFiles = files.filter(p -> p.getFileName().toString().endsWith(".json")).toList();
            assertEquals(5, jsonFiles.size(), "AGILE 域 5 张表应各生成一个 JSON 文件");
            for (Path file : jsonFiles) {
                assertTrue(Files.size(file) > 0, "备份文件不应为空：" + file);
            }
        }
    }

    @Test
    @DisplayName("保护表断言：任何域误含 users/template 等保护表都直接抛异常")
    void protectedTableAssertionRejects() {
        // 需求域误含 users → 必须拒绝
        assertThrows(IllegalStateException.class,
                () -> DataPurgeService.assertTablesNotProtected("REQUIREMENT", List.of("requirement", "users")));
        // 迭代域误含 template → 必须拒绝
        assertThrows(IllegalStateException.class,
                () -> DataPurgeService.assertTablesNotProtected("AGILE", List.of("sprint", "template")));
        // 仓库域误含 sys_role → 必须拒绝
        assertThrows(IllegalStateException.class,
                () -> DataPurgeService.assertTablesNotProtected("REPO", List.of("repo", "sys_role")));
        // DEMO_ACCOUNT 的 users/user_role 是唯一白名单例外
        assertDoesNotThrow(() -> DataPurgeService.assertTablesNotProtected(
                "DEMO_ACCOUNT", List.of("user_role", "users")));
    }

    @Test
    @DisplayName("演示账号域：目标集合含 admin 一律拒绝")
    void adminCannotBeDeleted() {
        assertThrows(BusinessException.class,
                () -> dataPurgeService.assertNoAdminInTargets(List.of("dev", "admin")));
        assertDoesNotThrow(() -> dataPurgeService.assertNoAdminInTargets(List.of("reqm", "dev", "qa", "biz")));
    }

    @Test
    @DisplayName("勾选 DEMO_ACCOUNT：只删 4 个演示账号，admin 保留")
    void demoAccountPurgeKeepsAdmin() {
        long usersBefore = count("SELECT COUNT(*) FROM users");
        assertTrue(usersBefore >= 5, "演示库应至少有 5 个账号");

        dataPurgeService.purge(
                request(List.of("DEMO_ACCOUNT"), DataPurgeService.CONFIRM_PHRASE, "123456", false),
                admin(), "127.0.0.1");

        assertEquals(1L, count("SELECT COUNT(*) FROM users WHERE username = 'admin'"), "admin 必须保留");
        assertEquals(0L, count("SELECT COUNT(*) FROM users WHERE username IN ('reqm','dev','qa','biz')"),
                "4 个演示账号应被删除");
    }

    // =====================================================================
    // 并发互斥（P0 回归用例）
    // =====================================================================

    /**
     * 并发互斥：6 个线程同时调用 {@code purge()}，只允许 1 个成功。
     *
     * <p><b>为什么必须是 NOT_SUPPORTED 事务：</b>类级 {@code @Transactional} 下测试事务永远不提交，
     * 子线程用独立连接读不到未提交数据，既测不出「提交先于解锁」的可见性，也会撞 H2 行锁；
     * 本用例自己走真实提交，并在 finally 里做快照还原。</p>
     *
     * <p><b>为什么造 200 行额外迭代数据 / 用 cost=4 的哈希：</b>把「赢家临界区」拉长、把「密码校验抖动」
     * 压平，使 6 个线程必然在赢家持锁期间发起 {@code tryLock()}，避免机器一快就偶发多成功（测试假失败）。</p>
     *
     * @param tempDir 备份临时目录（JUnit 自动清理）
     * @throws Exception 线程池/栅栏超时等基础设施异常
     */
    @Test
    @DisplayName("并发 6 线程同时执行：仅 1 个成功，其余 5 个 409「正在执行」，审计仅 1 条，被清域 0 行")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentPurgeAllowsExactlyOneWinner(@TempDir Path tempDir) throws Exception {
        DataPurgeService target = AopTestUtils.getTargetObject(dataPurgeService);
        Object originalBackupDir = ReflectionTestUtils.getField(target, "backupBaseDir");
        ReflectionTestUtils.setField(target, "backupBaseDir", tempDir.toAbsolutePath().normalize());

        List<String> tables = PurgeDomainEnum.AGILE.getTables();
        // 快照必须在灌数据之前取：还原时回到「用例执行前」的原始状态
        Map<String, List<Map<String, Object>>> snapshot = snapshot(tables);
        long auditMaxIdBefore = maxAuditId();

        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            seedConcurrentSprintRows(200);
            long expectedRows = tables.stream().mapToLong(t -> count("SELECT COUNT(*) FROM " + t)).sum();
            assertTrue(expectedRows > 200L, "被清域应有数据（含刚灌的 200 行），才能验证删除行数");

            // 同一 admin 操作人；只替换密码哈希为 cost=4 版本，其余字段（id/name）照旧用于审计
            User operator = admin();
            operator.setPasswordHash(CONCURRENT_HASH);

            int threads = 6;
            CyclicBarrier barrier = new CyclicBarrier(threads);
            List<Map<String, Object>> successes = Collections.synchronizedList(new ArrayList<>());
            List<BusinessException> conflicts = Collections.synchronizedList(new ArrayList<>());
            List<Throwable> unexpected = Collections.synchronizedList(new ArrayList<>());

            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    try {
                        // 6 个线程在同一时刻越过栅栏，随后几乎同时进入 purge() 的 tryLock()
                        barrier.await(10, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        unexpected.add(e);
                        return;
                    }
                    try {
                        successes.add(dataPurgeService.purge(
                                request(List.of("AGILE"), DataPurgeService.CONFIRM_PHRASE,
                                        CONCURRENT_PASSWORD, true),
                                operator, "127.0.0.1"));
                    } catch (BusinessException e) {
                        conflicts.add(e);
                    } catch (Throwable t) {
                        unexpected.add(t);
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get(120, TimeUnit.SECONDS);
            }

            assertEquals(List.of(), unexpected, "并发过程中不得出现非业务异常（重复删除/负行数/锁异常等）");
            assertEquals(1, successes.size(), "同一时刻只允许 1 个清除任务成功，实际成功 "
                    + successes.size() + " 个");
            assertEquals(threads - 1, conflicts.size(), "其余 " + (threads - 1) + " 个线程必须被 409 拒绝");

            for (BusinessException conflict : conflicts) {
                assertEquals(409, conflict.getCode(), "并发拒绝必须是 409，实际：" + conflict.getCode());
                assertTrue(conflict.getMessage().contains("正在执行"),
                        "拒绝文案应包含「正在执行」，实际：" + conflict.getMessage());
            }

            // 审计只留 1 条：证明「拿到锁的那次」才写了审计，其余请求没有夹带写入
            long auditRows = count("SELECT COUNT(*) FROM audit_log WHERE action = 'DATA_PURGE'"
                    + " AND id > " + auditMaxIdBefore);
            assertEquals(1L, auditRows, "并发执行后审计表应只有 1 条「数据清除」记录，实际 " + auditRows + " 条");

            // 被清域必须真空：没有重复删除残留，也没有负数/超额计数
            for (String table : tables) {
                assertEquals(0L, count("SELECT COUNT(*) FROM " + table),
                        "被清域的 " + table + " 应为 0 行");
            }
            Object totalDeleted = successes.get(0).get("totalDeleted");
            assertNotNull(totalDeleted, "回执必须包含 totalDeleted");
            assertEquals(expectedRows, ((Number) totalDeleted).longValue(),
                    "删除行数必须等于清除前的实际行数（重复计数会偏大）");
            assertNotNull(successes.get(0).get("backupPath"), "开启备份时回执必须带 backupPath 供人工清理");
        } finally {
            // 本用例不在测试事务内，必须自己把共享内存库还原，否则污染同 JVM 其他用例
            pool.shutdownNow();
            restore(tables, snapshot);
            jdbcTemplate.update("DELETE FROM audit_log WHERE id > ?", auditMaxIdBefore);
            ReflectionTestUtils.setField(target, "backupBaseDir", originalBackupDir);
        }
    }

    /** 灌入额外的迭代行，用于拉长并发用例中「赢家」的临界区（备份 + 删除耗时）。 */
    private void seedConcurrentSprintRows(int rows) {
        for (int i = 0; i < rows; i++) {
            jdbcTemplate.update("INSERT INTO sprint (id, code, name, status, created_at, updated_at)"
                            + " VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                    9_000_000L + i, "SPR-CONC-" + i, "并发测试迭代-" + i, "NOT_STARTED");
        }
    }

    /** 全表快照（列名与列序来自 ResultSet，用于无损还原）。 */
    private Map<String, List<Map<String, Object>>> snapshot(List<String> tables) {
        Map<String, List<Map<String, Object>>> snapshot = new LinkedHashMap<>();
        for (String table : tables) {
            snapshot.put(table, jdbcTemplate.queryForList("SELECT * FROM " + table));
        }
        return snapshot;
    }

    /** 按快照还原：先清空再逐行回插（表名均来自枚举常量，不含用户输入）。 */
    private void restore(List<String> tables, Map<String, List<Map<String, Object>>> snapshot) {
        for (String table : tables) {
            jdbcTemplate.update("DELETE FROM " + table);
            for (Map<String, Object> row : snapshot.getOrDefault(table, List.of())) {
                StringBuilder columns = new StringBuilder();
                StringBuilder holders = new StringBuilder();
                for (String column : row.keySet()) {
                    if (columns.length() > 0) {
                        columns.append(", ");
                        holders.append(", ");
                    }
                    columns.append(column);
                    holders.append('?');
                }
                jdbcTemplate.update("INSERT INTO " + table + " (" + columns + ") VALUES (" + holders + ")",
                        row.values().toArray());
            }
        }
    }

    /** 当前审计表最大 id（用于断言「本次只有 1 条」并精确清理本次写入行）。 */
    private long maxAuditId() {
        Long max = jdbcTemplate.queryForObject("SELECT COALESCE(MAX(id), 0) FROM audit_log", Long.class);
        return max == null ? 0L : max;
    }
}
