package com.bank.aird.db;

import com.bank.aird.ai.AiThreeState;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.service.parse.AiJsonParser;
import com.bank.aird.service.parse.ParseQualityRecorder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * <b>库级对账</b>：真实写入之后，{@code parse_level} 有值而 {@code parse_level_state} 为 NULL 的行必须是 0 条。
 *
 * <p>这是架构师提出、产品经理采纳的那条 SQL 判据：
 * {@code SELECT COUNT(*) FROM skill_execution_log WHERE parse_level IS NOT NULL AND parse_level_state IS NULL}
 * 必须为 0。</p>
 *
 * <p><b>它和 V29 的 {@code historicalRowsAreBackfilled} 不是同一条</b>：那条量的是<b>迁移刚跑完的空库</b>，
 * 恒为 0，验的是「回填语句执行过」；它<b>永远抓不到「writer 漏写」</b>——writer 漏写只在真的调用过
 * 一次解析链之后才显形。本条走真的 Spring 上下文、真的 {@code ParseQualityRecorder}、真的 H2，
 * 让第三个 writer 写一行，再对账。</p>
 *
 * <p><b>为什么必须在库上对账而不是在单测里断字段</b>：单测断的是「这个 writer 有没有贴 state」，
 * 库级对账断的是「<b>所有</b> writer 加起来有没有漏网的」。以后新增第四个 writer 忘了贴，
 * 单测（只认识已知的三个）不会红，这条会红。</p>
 *
 * <p>H2 内存库在测试间共享且迁移只在启动时跑一次，所以这里用<b>新增行数</b>而不是绝对值：
 * 先记下基线，写入，再断言增量里没有一个对不上。</p>
 */
@SpringBootTest
class ParseLevelStateReconciliationTest {

    private static final String TABLE = "skill_execution_log";

    /** 对不上的行：有级别、没状态。 */
    private static final String MISMATCHED =
            "SELECT COUNT(*) FROM " + TABLE + " WHERE parse_level IS NOT NULL AND parse_level_state IS NULL";

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ParseQualityRecorder qualityRecorder;

    @Test
    @DisplayName("R1 真实写入一条解析质量后，库里不许出现「有级别、无状态」的行")
    void qualityWriteLeavesNoMismatchedRow() {
        Integer before = jdbc.queryForObject(MISMATCHED, Integer.class);
        assertNotNull(before);

        AiJsonParser.ParsedJson parsed = new AiJsonParser.ParsedJson("{\"a\":1}", 2, false, false);
        qualityRecorder.record(910000000000001L, "REPO_SCOPE_RESOLVE", "deepseek-flash", parsed, false, 88L);

        Integer written = jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + TABLE + " WHERE requirement_id = ?", Integer.class, 910000000000001L);
        assertNotNull(written);
        assertEquals(1, written,
                "前提：这条必须真落库了（record-quality 默认 true）。实际写入=" + written
                        + "；若不落库，下面的对账是空转，会恒绿");

        Integer after = jdbc.queryForObject(MISMATCHED, Integer.class);
        assertNotNull(after);
        assertEquals(before, after,
                "解析质量 writer 写出的行必须自带 parse_level_state："
                        + "它写 parse_level 真值却不贴 state，库里就多出一条「有级别、无状态」，"
                        + "与「真的不知道」同形，而 V29 的口径是 NULL 只可能是漏写。"
                        + "对账前=" + before + "，对账后=" + after
                        + "（这条 SQL 就是架构师给的那条：SELECT COUNT(*) FROM " + TABLE
                        + " WHERE parse_level IS NOT NULL AND parse_level_state IS NULL）");
    }

    @Test
    @DisplayName("R2 写入的那一行状态必须是 APPLIED，不能是 UNKNOWN")
    void writtenRowStateIsApplied() {
        String state = jdbc.queryForObject(
                "SELECT parse_level_state FROM " + TABLE + " WHERE requirement_id = ?",
                String.class, 910000000000001L);
        assertNotNull(state, "R1 已写入的行必须能查到 state；查不到说明没落库");
        assertEquals(AiThreeState.APPLIED, state,
                "解析链真的跑过并算出了级别，就是 APPLIED。补 UNKNOWN 会把「写者漏写」"
                        + "永久伪装成「当时没有结论」——事后再也分不出来，等于这条改造白做");
    }
}
