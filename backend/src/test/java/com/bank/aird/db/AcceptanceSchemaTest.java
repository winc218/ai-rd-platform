package com.bank.aird.db;

import jakarta.persistence.Column;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V45 的<b>结果</b>断言（设计 §9 T-B 的 B1~B6）。
 *
 * <p><b>为什么不看 {@code @Column} 就完事</b>：本仓 {@code ddl-auto=none}，建表全靠 Flyway，
 * 实体注解在这个仓库里对库侧<b>没有约束力</b>——写 {@code nullable = true} 而列上仍挂着 NOT NULL
 * 完全可以编译、启动、跑单测，只在真正插入那一行时炸（V30 的教训：13 条红分散在十几个不相关的类里，
 * 从失败列表上看不出同一个病）。唯一有约束力的是库自己说的 {@code INFORMATION_SCHEMA}。</p>
 *
 * <p><b>六条不变量为什么用全表扫描验证</b>：它们约束的是"任何时刻库里的行"，
 * 而不是"某条测试自己造的行"。全表 COUNT 违例行 == 0 才能在别人（种子、别的用例留下的共享内存库）
 * 造出坏行时立刻红。注意断言的形状是"违例行数为 0"，<b>不是</b>"全库只有 N 行"——
 * 后者在共享内存库 + 种子的环境里永远不成立（设计 §9.1 约束 1）。</p>
 */
@SpringBootTest
@org.springframework.transaction.annotation.Transactional
class AcceptanceSchemaTest {

    private static final String BASIS = "acceptance_basis";
    private static final String AC = "acceptance_criteria";
    private static final String APPROVAL = "stage_approval";

    @Autowired
    private JdbcTemplate jdbc;

    private Map<String, Object> columnOf(String table, String column) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT is_nullable, column_default, data_type FROM information_schema.columns "
                        + "WHERE table_name = ? AND column_name = ?", table, column);
        assertFalse(rows.isEmpty(), table + " 缺列：" + column + "（V45 没建出来？）");
        return rows.get(0);
    }

    private long violations(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0L : n;
    }

    // ---------------- B1 ----------------

    @Test
    @DisplayName("B1 flyway_schema_history 里 version=45 且 success=true")
    void migrationRecordedAsSuccess() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT version, success FROM flyway_schema_history WHERE version = '45'");
        assertEquals(1, rows.size(), "V45 没有执行记录：迁移文件没被发现，或文件名不符合 Flyway 约定");
        assertEquals(Boolean.TRUE, rows.get(0).get("success"), "V45 执行失败（success=false）");
    }

    // ---------------- B2：六条不变量（全表扫描 0 违例） ----------------

    @Test
    @DisplayName("B2-① MANUAL ⟹ fact_id/fact_verdict_json 为 null 且 statement 非空白")
    void manualRowsCarryStatementOnly() {
        long bad = violations("SELECT COUNT(*) FROM acceptance_basis WHERE kind = 'MANUAL' AND ("
                + "fact_id IS NOT NULL OR fact_verdict_json IS NOT NULL "
                + "OR statement IS NULL OR TRIM(CAST(statement AS VARCHAR)) = '')");
        assertEquals(0L, bad, "人工声明行必须只有正文：fact_id/fact_verdict_json 应为空、statement 非空");
    }

    @Test
    @DisplayName("B2-② 系统依据 ⟹ fact_id/fact_verdict_json 非空且 statement 为 null")
    void factualRowsCarryFactOnly() {
        long bad = violations("SELECT COUNT(*) FROM acceptance_basis "
                + "WHERE kind IN ('REPORT_INGEST','COMMIT_VERIFY') AND ("
                + "fact_id IS NULL OR fact_verdict_json IS NULL OR statement IS NOT NULL)");
        assertEquals(0L, bad, "系统依据行必须指向一条事实记录并带结论快照，且不得带人工正文");
    }

    @Test
    @DisplayName("B2-③ voided_by_unaccept 与 voided_at 同进同出")
    void voidFlagAndTimeGoTogether() {
        long bad = violations("SELECT COUNT(*) FROM acceptance_basis WHERE "
                + "(voided_by_unaccept = TRUE AND voided_at IS NULL) "
                + "OR (voided_by_unaccept = FALSE AND voided_at IS NOT NULL)");
        assertEquals(0L, bad, "「已失效」与「失效时间」必须同时成立：只有一半的行会让审计算错");
    }

    @Test
    @DisplayName("B2-④ 轮次一致性：basis.accept_round ≤ ac.accept_round，且未作废的依据必须属于当前轮")
    void roundConsistency() {
        long ahead = violations("SELECT COUNT(*) FROM acceptance_basis b "
                + "JOIN acceptance_criteria a ON a.id = b.ac_id "
                + "WHERE b.accept_round > COALESCE(a.accept_round, 0)");
        assertEquals(0L, ahead, "依据的轮次不得超前于 AC 的最近验收轮次（写路径写错了轮次）");

        // 收紧后的不变量：**未作废的依据必须正好属于该 AC 的当前轮**。
        // 这是跨轮的存在性约束，能抓住"上一轮漏了作废"——那种行既未失效、也不属于当前轮，
        // 于是审计问"这条依据到底算不算"时没人答得出，而按轮内约束（整轮同状态）是查不出来的。
        // ac.accept_round 为 null 却有未作废依据，同样算违例（没有任何一轮可以认领它）。
        long orphanRound = violations("SELECT COUNT(*) FROM acceptance_basis b "
                + "JOIN acceptance_criteria a ON a.id = b.ac_id "
                + "WHERE b.voided_by_unaccept = FALSE "
                + "AND (a.accept_round IS NULL OR b.accept_round <> a.accept_round)");
        assertEquals(0L, orphanRound, "未作废的依据必须属于该 AC 的当前轮："
                + "否则它既没失效、也不生效（撤销时漏了作废，或验收时轮次没跟着加）");
    }

    @Test
    @DisplayName("B2-⑤ AC：accepted_at 非空 ⟹ accept_round ≥ 1；未验收 ⟹ 无开关标记、无免证")
    void acAcceptanceAttributesConsistent() {
        long missingRound = violations("SELECT COUNT(*) FROM acceptance_criteria "
                + "WHERE accepted_at IS NOT NULL AND (accept_round IS NULL OR accept_round < 1)");
        assertEquals(0L, missingRound, "已验收的 AC 必须有验收轮次（≥1）");

        long leftover = violations("SELECT COUNT(*) FROM acceptance_criteria WHERE accepted_at IS NULL AND ("
                + "gate_at_accept IS NOT NULL OR exempt_reason IS NOT NULL "
                + "OR exempt_by IS NOT NULL OR exempt_at IS NOT NULL)");
        assertEquals(0L, leftover, "未验收的 AC 不可能有「验收动作的属性」："
                + "开关标记与免证声明都只能由那次验收动作写入");
    }

    @Test
    @DisplayName("B2-⑥ AC：exempt_reason/exempt_by/exempt_at 三列同进同出")
    void exemptColumnsGoTogether() {
        long bad = violations("SELECT COUNT(*) FROM acceptance_criteria WHERE "
                + "(CASE WHEN exempt_reason IS NULL THEN 0 ELSE 1 END "
                + "+ CASE WHEN exempt_by IS NULL THEN 0 ELSE 1 END "
                + "+ CASE WHEN exempt_at IS NULL THEN 0 ELSE 1 END) NOT IN (0, 3)");
        assertEquals(0L, bad, "免证声明三列要么全空、要么全有：半截的免证声明无法审计是谁在什么时候声明的");
    }

    /**
     * B2-④ 的<b>反向控制</b>：真的造一行「未作废但不属于当前轮」，同一条 SQL 必须能数出它。
     *
     * <p><b>为什么必须有这条</b>：{@code assertEquals(0, violations)} 这类断言有一个天然的失效形态——
     * SQL 写错（列名拼错、JOIN 条件反了）时它<b>永远返回 0</b>，于是"零违例"是空跑而不是通过。
     * 造一行必然违例的数据、证明判据能数出来，才能说明前面那条 0 违例是真的。
     * 本方法的数据随事务回滚，不会污染全表扫描的断言。</p>
     */
    @Test
    @DisplayName("B2-④ 反向控制：造一行「未作废但属于上一轮」→ 判据必须数得出来（防 0 违例空跑）")
    void roundConsistencyCheckHasTeeth() {
        long acId = 9_600_000_777L;
        jdbc.update("INSERT INTO acceptance_criteria "
                + "(id, user_story_id, code, content, status, created_at, updated_at, accept_round, gate_at_accept) "
                + "VALUES (?, ?, ?, ?, 'CLARIFIED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 2, 'GATE_ON')",
                acId, 9_600_000_778L, "AC-TEETH-01", "反向控制用 AC");
        jdbc.update("INSERT INTO acceptance_basis "
                + "(id, ac_id, accept_round, seq, kind, statement, recorded_by, recorded_at, voided_by_unaccept) "
                + "VALUES (?, ?, 1, 1, 'MANUAL', '上一轮漏了作废的依据', ?, CURRENT_TIMESTAMP, FALSE)",
                9_600_000_779L, acId, 9_600_000_780L);

        long caught = violations("SELECT COUNT(*) FROM acceptance_basis b "
                + "JOIN acceptance_criteria a ON a.id = b.ac_id "
                + "WHERE b.voided_by_unaccept = FALSE "
                + "AND (a.accept_round IS NULL OR b.accept_round <> a.accept_round)");
        assertEquals(1L, caught, "判据数不出「未作废但属于上一轮」的行："
                + "那么 roundConsistency 的 0 违例就是空跑，不是通过");
    }

    // ---------------- B7：D11-pre 前置不变量 ----------------

    /**
     * {@code (acceptedBy is null) == (acceptedAt is null)} 全表成立。
     *
     * <p><b>为什么它是 D11 的前置</b>：{@code SprintService.acAccepted} 用的是 {@code acceptedBy}，
     * 门禁口径用的是 {@code acceptedAt}。两者只要出现"一个有一个没有"，D11 的两个数就不是同一件事，
     * 那时<b>先修写路径，不许调断言</b>。</p>
     */
    @Test
    @DisplayName("B7 / D11-pre：(acceptedBy is null) == (acceptedAt is null) 全表成立")
    void acceptedByAndAcceptedAtAreWrittenTogether() {
        long bad = violations("SELECT COUNT(*) FROM acceptance_criteria WHERE "
                + "(accepted_by IS NULL AND accepted_at IS NOT NULL) "
                + "OR (accepted_by IS NOT NULL AND accepted_at IS NULL)");
        assertEquals(0L, bad, "验收人与验收时间必须同进同出：写路径只写一个，会让"
                + "「已验收数」在两个页面上算出两个值（SprintService 用 acceptedBy，门禁用 acceptedAt）");
    }

    /**
     * B7 的<b>反向控制</b>：造一行「只有 acceptedAt 没有 acceptedBy」，判据必须数出 1。
     *
     * <p><b>⚠ 这种行正常路径造不出来</b>：{@code accept} 总是两个字段一起写、{@code unaccept}
     * 总是一起清，所以本用例只能<b>直接落库</b>插入。写在这里是为了防止下一个人试图用 API 造它——
     * 造不出来时正确的结论是"写路径是好的"，<b>不是</b>去放宽约束或删掉这条判据。</p>
     */
    @Test
    @DisplayName("B7 反向控制：造一行「只有 acceptedAt 没有 acceptedBy」→ 判据必须数得出来")
    void acceptedPairCheckHasTeeth() {
        jdbc.update("INSERT INTO acceptance_criteria "
                + "(id, user_story_id, code, content, status, created_at, updated_at, accepted_at) "
                + "VALUES (?, ?, ?, ?, 'CLARIFIED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                9_600_000_881L, 9_600_000_882L, "AC-TEETH-02", "反向控制用 AC（只写了一个字段）");

        long caught = violations("SELECT COUNT(*) FROM acceptance_criteria WHERE "
                + "(accepted_by IS NULL AND accepted_at IS NOT NULL) "
                + "OR (accepted_by IS NOT NULL AND accepted_at IS NULL)");
        assertEquals(1L, caught, "判据数不出来，B7 的 0 违例就是空跑");
    }

    // ---------------- B3 / B4：可空性 ----------------

    @Test
    @DisplayName("B3 AC 的 5 个新列 + stage_approval 的 2 个新列：可空且无默认值（历史行不回填）")
    void newColumnsAreNullableWithoutDefault() {
        String[][] columns = {
                {AC, "accept_round"}, {AC, "gate_at_accept"}, {AC, "exempt_reason"},
                {AC, "exempt_by"}, {AC, "exempt_at"},
                {APPROVAL, "acceptance_gate_result"}, {APPROVAL, "acceptance_gate_snapshot_json"}
        };
        for (String[] pair : columns) {
            Map<String, Object> col = columnOf(pair[0], pair[1]);
            assertEquals("YES", col.get("is_nullable"),
                    pair[0] + "." + pair[1] + " 必须可空：历史行没有这个事实，NOT NULL 会逼出编造值");
            assertNull(col.get("column_default"),
                    pair[0] + "." + pair[1] + " 不得有默认值：DEFAULT 等于替历史行先表个态（V43 的教训）。"
                            + "实际=" + col.get("column_default"));
        }
    }

    @Test
    @DisplayName("B4 acceptance_basis 的 6 个必备列必须是 NOT NULL")
    void basisRequiredColumnsAreNotNull() {
        for (String column : new String[]{"accept_round", "seq", "kind", "recorded_by",
                "recorded_at", "voided_by_unaccept"}) {
            Map<String, Object> col = columnOf(BASIS, column);
            assertEquals("NO", col.get("is_nullable"),
                    BASIS + "." + column + " 必须 NOT NULL：这些列一旦为空，"
                            + "「这条依据属于哪一轮、谁在什么时候挂的」就无法回答");
        }
    }

    // ---------------- B5：实体与库一致 ----------------

    /**
     * 字段名 → 列名：照 Spring Boot 的 {@code CamelCaseToUnderscoresNamingStrategy}
     * （本仓 Hibernate 用的就是它）。测试自己算列名时必须复刻这条规则，
     * 否则 {@code acId} 会被当成列名 {@code acId} 去查，得到"缺列"的假失败。
     */
    private static String columnNameOf(Field field, Column column) {
        if (!column.name().isEmpty()) {
            return column.name();
        }
        return field.getName().replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(java.util.Locale.ROOT);
    }

    @Test
    @DisplayName("B5 实体声明与库约束一致（@Column(nullable) 与 IS_NULLABLE 不得说两套话）")
    void entityDeclarationsAgreeWithDatabase() throws Exception {
        int checked = 0;
        for (Field field : com.bank.aird.entity.AcceptanceBasis.class.getDeclaredFields()) {
            Column column = field.getAnnotation(Column.class);
            if (column == null) {
                continue;
            }
            String columnName = columnNameOf(field, column);
            Map<String, Object> col = columnOf(BASIS, columnName);
            assertEquals(column.nullable(), "YES".equals(col.get("is_nullable")),
                    "AcceptanceBasis." + field.getName() + " 的 @Column(nullable=" + column.nullable()
                            + ") 与库里的 IS_NULLABLE=" + col.get("is_nullable") + " 不一致。"
                            + "ddl-auto=none 下注解没有约束力，只会误导下一个照着注解写代码的人");
            checked++;
        }
        assertTrue(checked >= 12, "只核对了 " + checked + " 个字段：实体字段被改名或删掉了吗？");

        assertEntityField("AcceptanceCriteria", "acceptRound", true);
        assertEntityField("AcceptanceCriteria", "gateAtAccept", true);
        assertEntityField("AcceptanceCriteria", "exemptReason", true);
        assertEntityField("AcceptanceCriteria", "exemptBy", true);
        assertEntityField("AcceptanceCriteria", "exemptAt", true);
        assertEntityField("StageApproval", "acceptanceGateResult", true);
        assertEntityField("StageApproval", "acceptanceGateSnapshotJson", true);
    }

    private void assertEntityField(String className, String fieldName, boolean nullable) throws Exception {
        Class<?> type = Class.forName("com.bank.aird.entity." + className);
        Field field = type.getDeclaredField(fieldName);
        Column column = field.getAnnotation(Column.class);
        assertNotNull(column, className + "." + fieldName + " 缺 @Column");
        assertEquals(nullable, column.nullable(),
                className + "." + fieldName + " 的 @Column(nullable) 应为 " + nullable);
    }

    // ---------------- B6：唯一键列序 ----------------

    @Test
    @DisplayName("B6 uk_basis_ac_seq 存在且列序为 (ac_id, seq)：列序反了就不防「同 AC 同序号」")
    void uniqueKeyColumnOrder() {
        // 先确认约束本身存在（而不是某个同名索引）：MySQL 上约束名与索引名相同，
        // H2 会给 UNIQUE 约束的**支撑索引**另起一个后缀名（实测 uk_basis_ac_seq_INDEX_7），
        // 所以这里按约束名查 table_constraints，再按其支撑索引名（前缀匹配）取列序。
        List<Map<String, Object>> constraints = jdbc.queryForList(
                "SELECT constraint_name FROM information_schema.table_constraints "
                        + "WHERE table_name = ? AND constraint_type = 'UNIQUE'", BASIS);
        assertTrue(constraints.stream().anyMatch(r -> "uk_basis_ac_seq".equalsIgnoreCase(
                        String.valueOf(r.get("constraint_name")))),
                "acceptance_basis 上没有名为 uk_basis_ac_seq 的 UNIQUE 约束，实际：" + constraints);

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT column_name FROM information_schema.index_columns "
                        + "WHERE table_name = ? AND index_name LIKE 'uk_basis_ac_seq%' "
                        + "ORDER BY ordinal_position", BASIS);
        assertFalse(rows.isEmpty(), "找不到 uk_basis_ac_seq 约束的支撑索引；acceptance_basis 上现有索引："
                + jdbc.queryForList("SELECT index_name, column_name FROM information_schema.index_columns "
                + "WHERE table_name = ? ORDER BY index_name, ordinal_position", BASIS));
        assertEquals(List.of("ac_id", "seq"),
                rows.stream().map(r -> String.valueOf(r.get("column_name"))).toList(),
                "唯一键的列序必须是 (ac_id, seq)");
    }
}
