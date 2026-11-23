package com.bank.aird.service;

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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>V38 迁移必须对存量库生效，但不能覆盖客户改过的提示词</b>。
 *
 * <p><b>为什么需要这条迁移</b>：B3 把提示词改在 {@code DataInitializer} 里，而它<b>只在空库播种</b>。
 * 已部署的库里 {@code skill_version.prompt_template} 还是旧句子 —— 也就是说线上其实没生效，
 * 模型照旧被告知「执行 mvn test + JaCoCo」「判定接口覆盖率 100%」，而平台既不执行命令、
 * 也没有接口覆盖率通道。</p>
 *
 * <p><b>为什么断言「客户自定义的不动」同样重要</b>：迁移是本仓唯一会自动改数据的东西。
 * 写成无条件 UPDATE，就会把客户精心调过的提示词冲掉，而且不会有任何报错 —— 这类"修一个问题、
 * 顺手毁一份配置"的事故，比原问题更难发现。</p>
 *
 * <p>执行方式：直接读 classpath 上的迁移文件并按 {@code ;} 拆开跑（本仓没有"迁移单测"先例）。
 * 好处是<b>测的就是将要上线的那个文件</b>，而不是测试里另抄一份 SQL。</p>
 */
@SpringBootTest
@Transactional
class SkillPromptMigrationTest {

    private static final String MIGRATION = "db/migration/V38__skill_prompt_honesty_update.sql";

    /** 旧原文（逐字，取自 B3 之前的 DataInitializer）。迁移的条件就是按它匹配的。 */
    private static final String OLD_UNIT = "# 角色\n你是质量门禁守卫。\n# 任务\n"
            + "执行 mvn test + JaCoCo，判定行覆盖率≥90%、分支覆盖率100%、用例通过率100%。";
    private static final String OLD_API = "# 角色\n你是质量门禁守卫。\n# 任务\n"
            + "执行接口测试，判定接口覆盖率 100%、无阻断失败。";
    private static final String OLD_CASE = "# 角色\n你是接口测试专家。\n# 任务\n"
            + "为全部对外接口生成测试案例（含鉴权/异常/边界），输出接口覆盖清单。";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** 当前库里某技能 1.0.0 的提示词。 */
    private String promptOf(String skillCode) {
        List<String> rows = jdbcTemplate.queryForList(
                "SELECT sv.prompt_template FROM skill_version sv JOIN skill s ON s.id = sv.skill_id "
                        + "WHERE s.skill_code = ? AND sv.version = '1.0.0'", String.class, skillCode);
        assertEquals(1, rows.size(), "种子数据应恰有一条 1.0.0：" + skillCode);
        return rows.get(0);
    }

    private void setPrompt(String skillCode, String text) {
        int n = jdbcTemplate.update(
                "UPDATE skill_version SET prompt_template = ? WHERE version = '1.0.0' AND skill_id IN "
                        + "(SELECT id FROM skill WHERE skill_code = ?)", text, skillCode);
        assertEquals(1, n, "夹具没写进去：" + skillCode);
    }

    /** 读迁移文件、去掉注释行、按分号拆成可执行语句。 */
    private List<String> migrationStatements() throws IOException {
        String sql = new ClassPathResource(MIGRATION).getContentAsString(StandardCharsets.UTF_8);
        assertTrue(sql.length() > 500, "迁移文件没读到或过短：" + sql.length());
        List<String> out = new ArrayList<>();
        for (String stmt : sql.split(";")) {
            StringBuilder cleaned = new StringBuilder();
            for (String line : stmt.split("\n")) {
                if (line.trim().startsWith("--")) {
                    continue;
                }
                cleaned.append(line).append('\n');
            }
            String s = cleaned.toString().trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        assertTrue(out.size() >= 3, "迁移应至少三条 UPDATE，实际 " + out.size());
        return out;
    }

    /**
     * 执行迁移，返回受影响行数。
     *
     * <p>用 {@code update()} 而不是 {@code execute()}：行数是「条件到底命中没有」的**直接证据**，
     * 只比对最终文本的话，「本来就是新文案」和「条件没命中」看起来一样。</p>
     */
    private int runMigration() throws IOException {
        int affected = 0;
        for (String stmt : migrationStatements()) {
            affected += jdbcTemplate.update(stmt);
        }
        return affected;
    }

    // ---------- 判据 1：旧文案 → 升级成新文案 ----------

    @Test
    @DisplayName("判据1 库里是旧文案：跑 V38 后变成与代码一致的新文案（三条都升级）")
    void oldPromptsAreUpgraded() throws IOException {
        // 「新文案」取自当前代码播种出来的值（先把种子值记下来，再覆盖成旧文案）
        String newUnit = promptOf("unit_test_verify");
        String newApi = promptOf("api_test");
        String newCase = promptOf("api_case_gen");
        // 元断言：新文案必须真的不同于旧文案，否则这条用例什么也没证明
        assertNotEquals(OLD_UNIT, newUnit);
        assertNotEquals(OLD_API, newApi);
        assertNotEquals(OLD_CASE, newCase);

        setPrompt("unit_test_verify", OLD_UNIT);
        setPrompt("api_test", OLD_API);
        setPrompt("api_case_gen", OLD_CASE);

        assertEquals(3, runMigration(), "三条旧文案应各命中一行（候选行 → 更新行）");

        assertEquals(newUnit, promptOf("unit_test_verify"),
                "存量库里的旧提示词必须被升级（否则线上模型照旧被告知「执行 mvn test」）");
        assertEquals(newApi, promptOf("api_test"), "api_test 同源问题");
        assertEquals(newCase, promptOf("api_case_gen"), "api_case_gen 承诺过「全部对外接口」");
    }

    // ---------- 判据 2：客户自定义过的不许动 ----------

    @Test
    @DisplayName("判据2 客户改过的提示词：跑 V38 后一个字都不变")
    void customizedPromptsAreNotOverwritten() throws IOException {
        String custom = "# 角色\n你是本行质量门禁。\n# 任务\n只判读回传报告，本行禁用「接口覆盖率」这一说法。";
        setPrompt("unit_test_verify", custom);
        setPrompt("api_test", custom);
        setPrompt("api_case_gen", custom);

        assertEquals(0, runMigration(),
                "客户改过的行不该被任何一条 UPDATE 命中（命中 0 行才是「不动」的硬证据）");

        assertEquals(custom, promptOf("unit_test_verify"),
                "客户改过的提示词不许被迁移覆盖（条件更新必须按旧原文逐字匹配）");
        assertEquals(custom, promptOf("api_test"), "同上");
        assertEquals(custom, promptOf("api_case_gen"), "同上");
    }

    // ---------- 判据 3：幂等 ----------

    @Test
    @DisplayName("判据3 幂等：连跑两次，第二次不会把已经升过级的再改一次")
    void migrationIsIdempotent() throws IOException {
        String newUnit = promptOf("unit_test_verify");
        setPrompt("unit_test_verify", OLD_UNIT);

        assertEquals(1, runMigration(), "第一次应命中 1 行");
        String afterFirst = promptOf("unit_test_verify");
        assertEquals(0, runMigration(), "第二次必须 0 行（幂等：条件已不成立）");
        String afterSecond = promptOf("unit_test_verify");

        assertEquals(newUnit, afterFirst);
        assertEquals(afterFirst, afterSecond, "迁移必须是幂等的（第二次条件已不成立）");
    }

    // ---------- 判据 4：新文案本身满足 B3 的口径 ----------

    @Test
    @DisplayName("判据4 升级后的文案确实不再声称「执行」与「接口覆盖率」")
    void upgradedPromptsMatchTheHonestyRequirement() {
        assertNotNull(promptOf("unit_test_verify"));
        // 代码播种值即升级目标：直接断言它（V38 的 SET 部分与它逐字一致）
        String unit = promptOf("unit_test_verify");
        assertTrue(unit.contains("回传") && !unit.contains("mvn"),
                "单测验证提示词要么「回传」、要么不许出现 mvn：" + unit);
        String api = promptOf("api_test");
        assertTrue(api.contains("未接入") && api.contains("不得"),
                "接口测试提示词要写明「未接入」与「不得声称」：" + api);
    }
}
