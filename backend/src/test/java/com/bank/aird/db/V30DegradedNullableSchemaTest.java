package com.bank.aird.db;

import com.bank.aird.entity.SkillExecutionLog;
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
 * V30 的<b>结果</b>断言：{@code skill_execution_log.degraded} 真的变成了可空。
 *
 * <p><b>这个类为什么存在</b>：三态改造把实体改成了 {@code @Column(nullable = true)}，
 * 但库侧一直是 V13 的 {@code degraded BOOLEAN NOT NULL DEFAULT FALSE}。两边对同一件事
 * 说两套话，编译期、启动期都不报，只在<b>真正插入那一行时</b>炸：
 * {@code NULL not allowed for column "degraded"}（H2 23502）——
 * 全量 798 条里 13 条红全是这一条根因，而它们分散在十几个不相关的测试类里，
 * 从失败列表上看不出是同一个病。</p>
 *
 * <p><b>为什么 @Column(nullable) 不能当判据</b>：它只是给 schema 生成用的提示。
 * 本项目 {@code ddl-auto=none}，建表全靠 Flyway，所以它在这个仓库里等于一行注释——
 * 写 {@code nullable = true} 而列上仍挂着 NOT NULL 是完全可以编译、可以启动、可以跑单测的。
 * 唯一有约束力的是库自己说的 {@code INFORMATION_SCHEMA}。</p>
 */
@SpringBootTest
class V30DegradedNullableSchemaTest {

    private static final String TABLE = "skill_execution_log";

    @Autowired
    private JdbcTemplate jdbc;

    private Map<String, Object> columnOf(String columnName) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT is_nullable, column_default FROM information_schema.columns "
                        + "WHERE table_name = ? AND column_name = ?",
                TABLE, columnName);
        assertFalse(rows.isEmpty(), TABLE + " 缺列：" + columnName + "（迁移没建出来？）");
        return rows.get(0);
    }

    @Test
    @DisplayName("degraded 变成可空且默认值被清掉——失败行没有「是否降级」这个事实")
    void degradedIsNullableWithNoDefault() {
        Map<String, Object> col = columnOf("degraded");
        assertEquals("YES", col.get("is_nullable"),
                "degraded 必须可空：V13 建的是 BOOLEAN NOT NULL DEFAULT FALSE，"
                        + "而 writeFailureRow 一次都没 setDegraded —— 失败行每插一条就撞一次约束。"
                        + "实际 COLUMN_DEFAULT=" + col.get("column_default"));
        assertNull(col.get("column_default"),
                "degraded 的默认值必须清掉：留着 FALSE 等于每条新行先声明「没降级」，"
                        + "这正是 retried 犯过的错（「没写」被伪装成「答否」）。实际="
                        + col.get("column_default"));
    }

    @Test
    @DisplayName("实体声明与库约束必须一致：实体说可空、列就必须真的可空")
    void entityDeclarationAgreesWithDatabase() throws Exception {
        // 这条钉的是「半改」这个形状本身：谁再把某个三态字段从 `= false` 改成可空
        // 而不同时放开列约束，这里立刻红，不用等全量跑到失败路径。
        for (String name : new String[]{"retried", "degraded", "parseLevelState"}) {
            Field f = SkillExecutionLog.class.getDeclaredField(name);
            Column c = f.getAnnotation(Column.class);
            assertNotNull(c, name + " 缺 @Column");
            Map<String, Object> col = columnOf(columnAnnotationName(f, c));
            assertEquals(c.nullable(), "YES".equals(col.get("is_nullable")),
                    name + " 的实体现与库对同一件事说了两套话："
                            + "@Column(nullable=" + c.nullable() + ") 而 IS_NULLABLE="
                            + col.get("is_nullable") + "。"
                            + "ddl-auto=none 下注解没有约束力，只会误导下一个照着注解写代码的人。");
        }
    }

    private static String columnAnnotationName(Field f, Column c) {
        return c.name() == null || c.name().isEmpty() ? f.getName() : c.name();
    }

    @Test
    @DisplayName("失败留痕写入时 degraded 如实留 NULL，不许被 DEFAULT 谎报成 false")
    void failurePathCanPersistNullDegraded() {
        // 覆盖的是「能不能写进去」这件事：约束放开之前，这条 INSERT 直接 23502。
        Integer inserted = jdbc.update(
                "INSERT INTO " + TABLE + " (id, requirement_id, stage, exec_status, round_no, degraded) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                900000000000002L, 1L, "SPEC_REVIEW", "FAILED", 0, null);
        assertEquals(1, inserted);
        try {
            Boolean degraded = jdbc.queryForObject(
                    "SELECT degraded FROM " + TABLE + " WHERE id = ?", Boolean.class,
                    900000000000002L);
            assertNull(degraded,
                    "失败行不写 degraded 时必须落 NULL（= 不知道）。"
                            + "若这里拿到 FALSE，说明列的 DEFAULT 还在，那条假事实又被写回来了。");
        } finally {
            jdbc.update("DELETE FROM " + TABLE + " WHERE id = ?", 900000000000002L);
        }
    }

    @Test
    @DisplayName("成功路径仍能写明确的 degraded 值——放开约束不等于放弃写入")
    void successPathStillWritesExplicitValue() {
        Integer inserted = jdbc.update(
                "INSERT INTO " + TABLE + " (id, requirement_id, stage, exec_status, round_no, degraded) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                900000000000003L, 1L, "SPEC_REVIEW", "DEGRADED", 0, true);
        assertEquals(1, inserted);
        try {
            Boolean degraded = jdbc.queryForObject(
                    "SELECT degraded FROM " + TABLE + " WHERE id = ?", Boolean.class,
                    900000000000003L);
            assertTrue(Boolean.TRUE.equals(degraded), "明确降级的行必须能写 TRUE");
        } finally {
            jdbc.update("DELETE FROM " + TABLE + " WHERE id = ?", 900000000000003L);
        }
    }
}
