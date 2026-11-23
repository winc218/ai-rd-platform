package com.bank.aird.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V39 的权限点部分：{@code evidence:export} 存在、只授平台管理员与 QA、且迁移可重复执行。
 *
 * <p><b>为什么不复用 {@code menu:system}</b>：那是"系统管理菜单"，把业务证据导出挂在它下面，
 * 业务/QA 角色拿不到，只能找管理员代导（一次人工排队）。<b>为什么不授开发人员</b>：导出件含全阶段内容
 * 与「为什么不是上一档」，属审计材料。这两条都是"权限范围"的决定，必须被测试钉住——
 * 权限被"顺手全授"带上，是这仓已经出现过的问题（V32 的注释里就记着）。</p>
 */
@SpringBootTest
@Transactional
class EvidenceExportPermissionTest {

    private static final String V39 =
            "db/migration/V39__verify_changed_file_count_and_evidence_export_permission.sql";
    private static final String V40 =
            "db/migration/V40__report_tree_binding.sql";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 把若干迁移文件拆成可重复执行的语句（跳过注释与 {@code ALTER TABLE}）。
     *
     * <p>两个文件都要读：权限点由 V39 建、V40 补授需求管理员。只重放 V39 会得出「两条授权」，
     * 而真实库里是三条——那会让"幂等"这条判据在一个与生产不同的库上变绿。</p>
     */
    private List<String> statements(String... files) throws IOException {
        List<String> out = new ArrayList<>();
        for (String file : files) {
            String sql = new ClassPathResource(file).getContentAsString(StandardCharsets.UTF_8);
            assertTrue(sql.length() > 200, "迁移文件没读到：" + file + "（" + sql.length() + "）");
            for (String stmt : sql.split(";")) {
                StringBuilder cleaned = new StringBuilder();
                for (String line : stmt.split("\n")) {
                    if (line.trim().startsWith("--")) {
                        continue;
                    }
                    cleaned.append(line).append('\n');
                }
                String text = cleaned.toString().trim();
                // ALTER TABLE 由 Flyway 只跑一次，本身不可重复执行（列已存在会报错）；
                // 这里要验的"可重复执行"是针对 INSERT 的 NOT EXISTS 写法。
                if (!text.isEmpty() && !text.toUpperCase(java.util.Locale.ROOT).startsWith("ALTER TABLE")) {
                    out.add(text);
                }
            }
        }
        return out;
    }

    @Test
    @DisplayName("menu 105 = evidence:export，挂在需求详情(7)下；授平台管理员(1)、需求管理员(2)、QA(4)")
    void permissionSeededToExpectedRoles() {
        List<String> rows = jdbcTemplate.queryForList(
                "select permission_code from menu where id = 105", String.class);
        assertEquals(1, rows.size(), "V39 应建出 menu 105");
        assertEquals("evidence:export", rows.get(0));

        String type = jdbcTemplate.queryForObject("select type from menu where id = 105", String.class);
        assertEquals("BUTTON", type, "导出是按钮级权限点，不是菜单");
        Long parent = jdbcTemplate.queryForObject("select parent_id from menu where id = 105", Long.class);
        assertEquals(7L, parent, "与 report:ingest(104) 同域（需求详情）");

        List<Integer> granted = jdbcTemplate.queryForList(
                "select role_id from role_menu where menu_id = 105 order by role_id", Integer.class);
        // 【扩权记录】V39 原定「平台管理员 + QA」，V40 追加需求管理员(2)：
        // 导出件是投产/审计材料，需求管理员是需求文档与投产计划的责任人，
        // 让他去借 QA 的号导出不合理。开发人员(3) 仍然只读不导——这条没变。
        assertEquals(List.of(1, 2, 4), granted,
                "若本次有意扩权，请同步改断言并在提交说明里写清为什么");

        Integer devOrBiz = jdbcTemplate.queryForObject(
                "select count(*) from role_menu where menu_id = 105 and role_id in (3, 5)", Integer.class);
        assertNotNull(devOrBiz);
        assertEquals(0, devOrBiz, "开发人员/业务不授导出权（导出件属审计材料；开发只看得到 GET .../evidence）");
    }

    @Test
    @DisplayName("迁移可重复执行：再跑一遍不会产生重复的 menu / role_menu 行")
    void migrationIsIdempotent() throws IOException {
        jdbcTemplate.update("delete from role_menu where menu_id = 105");
        jdbcTemplate.update("delete from menu where id = 105");
        for (String stmt : statements(V39, V40)) {
            jdbcTemplate.update(stmt);
        }
        int menus = jdbcTemplate.queryForObject("select count(*) from menu where id = 105", Integer.class);
        int grants = jdbcTemplate.queryForObject(
                "select count(*) from role_menu where menu_id = 105", Integer.class);
        assertEquals(1, menus);
        assertEquals(3, grants, "三条授权：平台管理员 / 需求管理员 / QA");

        // 第二遍：NOT EXISTS 应让所有语句都命中 0 行
        int affected = 0;
        for (String stmt : statements(V39, V40)) {
            affected += jdbcTemplate.update(stmt);
        }
        assertEquals(0, affected, "重复执行不该再插入任何行");
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from menu where id = 105", Integer.class));
        assertEquals(3, jdbcTemplate.queryForObject(
                "select count(*) from role_menu where menu_id = 105", Integer.class));
    }
}
