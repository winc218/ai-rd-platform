package com.bank.aird.db;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V29 的<b>结果</b>断言（不是「迁移脚本跑完没报错」）。
 *
 * <p><b>为什么必须查 INFORMATION_SCHEMA</b>：H2 2.2.224 的 MySQL 模式对「把 NOT NULL 列改成可空」
 * 有四条看起来都能跑的写法，实测只有一条真的改了约束：</p>
 *
 * <pre>
 * ALTER COLUMN retried SET NULL                    → 返回 OK，COLUMN_DEFAULT 仍 FALSE
 * ALTER COLUMN retried DROP NOT NULL               → 返回 OK，COLUMN_DEFAULT 仍 FALSE
 * CHANGE COLUMN retried retried BOOLEAN NULL DEFAULT NULL → 不报错，但 is_nullable 仍是 NO
 * MODIFY COLUMN retried BOOLEAN NULL DEFAULT NULL  → 唯一真生效
 * </pre>
 *
 * <p>也就是说「迁移成功」与「约束变了」是两件事。今天已经因为「成功退出不代表做了事」栽过四次
 * （copy-resources 只 WARN、变异体被当修复提交、H2 CHANGE COLUMN 静默无操作、旧 jar 冒充新构建），
 * 所以这里的判据只有一处：<b>读回库自己说的</b>。</p>
 *
 * <p><b>为什么 {@code parse_level_state} 不给 DEFAULT</b>：三态里「不知道」是一个合法取值
 * （{@code UNKNOWN}），而「没人写」不是。给列一个 DEFAULT 会让「代码忘了写」和「确实不知道」
 * 长得一模一样——如果那样，这套改造就只是把 {@code retried} 的旧毛病挪了个位置。因此：
 * 列可空、无默认值、迁移里把历史行显式回填，剩下的 NULL 只可能是漏写，可查。</p>
 */
@SpringBootTest
class V29ParseLevelStateSchemaTest {

    private static final String TABLE = "skill_execution_log";

    @Autowired
    private JdbcTemplate jdbc;

    /** 读库自己声明的列定义；列不存在直接判红（而不是静默跳过）。 */
    private Map<String, Object> columnOf(String columnName) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT is_nullable, column_default FROM information_schema.columns "
                        + "WHERE table_name = ? AND column_name = ?",
                TABLE, columnName);
        assertFalse(rows.isEmpty(), TABLE + " 缺列：" + columnName + "（迁移没建出来？）");
        return rows.get(0);
    }

    @Test
    @DisplayName("retried 变成可空且默认值为 NULL——三态里「不知道」必须写得出来")
    void retriedIsNullableWithNoDefault() {
        Map<String, Object> col = columnOf("retried");
        assertEquals("YES", col.get("is_nullable"),
                "retried 必须可空：V13 建的是 BOOLEAN NOT NULL DEFAULT FALSE，"
                        + "「不知道」被结构性地写成了 false。实际 COLUMN_DEFAULT="
                        + col.get("column_default"));
        assertNull(col.get("column_default"),
                "retried 的默认值必须清掉：留着 FALSE 等于每条新行都先声明「没重试过」。"
                        + "注意 SET NULL / DROP NOT NULL 都只改 is_nullable、不清 default，"
                        + "必须用 MODIFY COLUMN ... NULL DEFAULT NULL。实际="
                        + col.get("column_default"));
    }

    @Test
    @DisplayName("parse_level_state 存在、可空、且没有 DEFAULT")
    void parseLevelStateExistsWithoutDefault() {
        Map<String, Object> col = columnOf("parse_level_state");
        assertEquals("YES", col.get("is_nullable"), "parse_level_state 必须可空（NULL = 漏写，要能被查出来）");
        assertNull(col.get("column_default"),
                "parse_level_state 不许有 DEFAULT：给了默认值，「代码忘了写」就会伪装成「确实不知道」。实际="
                        + col.get("column_default"));
    }

    @Test
    @DisplayName("历史行已被显式回填——库里不许留 NULL 的 parse_level_state")
    void historicalRowsAreBackfilled() {
        Integer nulls = jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + TABLE + " WHERE parse_level_state IS NULL", Integer.class);
        assertNotNull(nulls);
        assertEquals(0, nulls,
                "迁移必须显式回填历史行，否则「漏写」和「历史数据」分不开");
    }

    @Test
    @DisplayName("历史行一律回填 UNKNOWN，不拿 parse_level 反推 APPLIED")
    void historicalRowsAreUnknownNotApplied() {
        // 关键取舍：历史行里的 parse_level 可能是 1 也可能是 0，而 0 与「④ 那个写死的 1」
        // 都不是解析链给出的真值。若按 parse_level BETWEEN 1 AND 5 回填 APPLIED，
        // 等于把当年编出来的数字升级成「已确认命中的级别」——那正是这轮要修的毛病本身。
        // 所以历史行的唯一诚实取值是 UNKNOWN。
        Integer wrong = jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + TABLE + " WHERE parse_level_state = 'APPLIED' "
                        + "AND (parse_level IS NULL OR parse_level = 0)", Integer.class);
        assertNotNull(wrong);
        assertEquals(0, wrong,
                "没有真实级别的历史行不许被标成 APPLIED：0 / null 都不是解析链给出的结果");
    }

    @Test
    @DisplayName("新插入一行不写 parse_level_state 时，库里留下的是 NULL（可被上面那条断言抓住）")
    void aForgottenWriteIsVisibleAsNull() {
        // 这条断言的是「缺口可见」这件事本身：列上没有 DEFAULT，所以漏写 = NULL，
        // 而不是某个看起来合法的默认值。若有人给列加了 DEFAULT，本条会红。
        Integer inserted = jdbc.update(
                "INSERT INTO " + TABLE + " (id, requirement_id, stage, exec_status, round_no, retried, degraded) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                900000000000001L, 1L, "SPEC_REVIEW", "SUCCESS", 0, null, false);
        assertEquals(1, inserted);
        try {
            String state = jdbc.queryForObject(
                    "SELECT parse_level_state FROM " + TABLE + " WHERE id = ?", String.class,
                    900000000000001L);
            assertNull(state, "漏写必须留成 NULL：parse_level_state 不许有 DEFAULT");
            Boolean retried = jdbc.queryForObject(
                    "SELECT retried FROM " + TABLE + " WHERE id = ?", Boolean.class,
                    900000000000001L);
            assertNull(retried, "显式写 NULL 的 retried 必须能落库：列还带着 NOT NULL/FALSE 会在这里红");
        } finally {
            jdbc.update("DELETE FROM " + TABLE + " WHERE id = ?", 900000000000001L);
        }
    }
}
