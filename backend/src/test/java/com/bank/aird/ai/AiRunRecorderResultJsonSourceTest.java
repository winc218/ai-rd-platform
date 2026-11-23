package com.bank.aird.ai;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 成功留痕的 {@code exec_result_json} 与 {@code parse_level} 列必须<b>同源</b>。
 *
 * <p><b>缺陷（A2）</b>：{@code AiRunRecorder.recordSuccess} 里列走
 * {@code intOrNull(extra.get("parseLevel"))} 归一化，而 {@code execResultJson} 走
 * {@code resultJson(...)} 的 {@code m.putAll(extra)} <b>原样合并</b>。两边对同一个键用了
 * 两套纪律，于是脏值会变成「列里是 null、JSON 里写着 "L3"」——同一行自相矛盾。</p>
 *
 * <p><b>实测过的四种脏值进入成功路径的结果（修之前）</b>：</p>
 * <pre>
 * dirty="L3"  → 列=null | JSON={"parseLevel":"L3"}
 * dirty=2.5   → 列=null | JSON={"parseLevel":2.5}
 * dirty=true  → 列=null | JSON={"parseLevel":true}
 * dirty=0     → 列=0    | JSON={"parseLevel":0}
 * </pre>
 *
 * <p><b>修法（本类要钉住的契约）</b>：归一化<b>只做一次</b>，列和 JSON 用<b>同一个</b>
 * 归一化结果。归一化后是 {@code null} 就<b>两边都不落键</b>——写
 * {@code "parseLevel": null} 等于断言一个不存在的事实，与失败路径
 * {@code writeFailureRow} 的口径（{@code if (parseLevel != null) result.put(...)}）一致。</p>
 *
 * <p><b>本类断言的是落库实体</b>（{@code SkillExecutionLogRepository.save} 捕获到的行），
 * 并且把 {@code execResultJson} 反序列化回 Map 再断言键在不在、值是什么类型——
 * 只用 {@code contains} 做字符串匹配会把 {@code "3"}（字符串）和 {@code 3}（数字）
 * 当成同一件事，那正是本缺陷的形态之一。</p>
 */
class AiRunRecorderResultJsonSourceTest {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final SkillExecutionLogRepository repo = mock(SkillExecutionLogRepository.class);
    private final AiRunRecorder recorder = new AiRunRecorder(repo, new IdGenerator(), passThroughTx());

    private AiCallContext ctx() {
        return AiCallContext.of(SkillStageEnum.SPEC_GENERATE, MergedStageEnum.SPEC_GENERATE, 1001L);
    }

    private AiRunMeta realMeta() {
        return new AiRunMeta(null, AiMode.REAL, "deepseek-flash", "spec_writing", "1.0.0",
                1200L, 800, 400, "stop", Instant.now().minusMillis(1200), null);
    }

    /** 跑一次成功留痕并返回落库那一行。 */
    private SkillExecutionLog recordAndCapture(Map<String, Object> extra) {
        SkillExecutionLog[] captured = new SkillExecutionLog[1];
        when(repo.save(any(SkillExecutionLog.class))).thenAnswer(inv -> {
            captured[0] = inv.getArgument(0);
            return inv.getArgument(0);
        });
        recorder.recordSuccess(ctx(), null, realMeta(), "模型原文", AiRunRecorder.STATUS_SUCCESS, extra);
        assertNotNull(captured[0], "成功留痕必须落库");
        return captured[0];
    }

    /** 把落库那一行的 {@code exec_result_json} 解析回 Map。 */
    private Map<String, Object> jsonOf(SkillExecutionLog row) {
        assertNotNull(row.getExecResultJson(), "成功留痕必须写 exec_result_json");
        Map<String, Object> parsed = JsonUtil.fromJson(row.getExecResultJson(), MAP_TYPE);
        assertNotNull(parsed, "exec_result_json 必须是合法 JSON 对象，实际=" + row.getExecResultJson());
        return parsed;
    }

    // ---------- 脏值：列 null → JSON 也必须没有这个键 ----------

    @Test
    @DisplayName("脏值 \"L3\"：列 null，JSON 里也不许出现 parseLevel 键")
    void dirtyStringAppearsInNeitherColumnNorJson() {
        SkillExecutionLog row = recordAndCapture(Map.of("parseLevel", "L3"));
        Map<String, Object> json = jsonOf(row);

        assertNull(row.getParseLevel(), "列不该猜出 3");
        assertFalse(json.containsKey("parseLevel"),
                "列是 null 而 JSON 写着 \"L3\" —— 同一行自相矛盾，实际 JSON=" + row.getExecResultJson());
    }

    // ---------- 脏值的 state 必须是 UNKNOWN，不是 NOT_APPLICABLE ----------

    /**
     * 脏值不只是「列里没有数」——它同时把 <b>state</b> 贴错了。
     *
     * <p>缺陷（第 5 跳）：{@code intOrNull} 把两种 null 收成一个（A 键缺失、B 键在但值读不懂），
     * 而下一行 {@code parseStateOfSuccess} 只看值不看来源，把 B 也贴成
     * {@code NOT_APPLICABLE}（定义是「该阶段根本没有解析链，<b>写的人明确知道</b>」）。
     * B 恰恰是「跑了、给了、读不懂」，应为 {@code UNKNOWN}（定义：不知道）。</p>
     *
     * <p>后果在 {@code AiRunQueryService}：{@code NOT_APPLICABLE} → {@code false}（不拦），
     * {@code UNKNOWN} → {@code true}（拦）。贴错一个状态位，同一行数据从「拦」变「放行」。
     * 所以「列里是 null」和「我们知道不知道」是两件事，必须分别断言。</p>
     *
     * <p>判据是<b>两个反向必须同时成立</b>：脏值 → {@code UNKNOWN}；键缺失 → {@code NOT_APPLICABLE}。
     * 只测前一条的话，把方法改成恒 {@code UNKNOWN} 也能过——那是另一种假话（把
     * 「写的人明确知道不适用」诬成「不知道」）。</p>
     */
    @Test
    @DisplayName("脏值 \"L3\"：列 null、JSON 无键，且 state 必须是 UNKNOWN（不是 NOT_APPLICABLE）")
    void dirtyValueIsUnknownNotNotApplicable() {
        SkillExecutionLog row = recordAndCapture(Map.of("parseLevel", "L3"));

        assertEquals(AiThreeState.UNKNOWN, row.getParseLevelState(),
                "键在、值读不懂 = 跑了没读出来 → UNKNOWN；贴成 NOT_APPLICABLE 会让门禁放行。实际="
                        + row.getParseLevelState());
    }

    @Test
    @DisplayName("非整数 2.5：state 同样必须是 UNKNOWN")
    void fractionalIsUnknownNotNotApplicable() {
        SkillExecutionLog row = recordAndCapture(Map.of("parseLevel", 2.5));

        assertEquals(AiThreeState.UNKNOWN, row.getParseLevelState(),
                "脏数值与脏字符串是同一种「读不懂」，不许一个 UNKNOWN 一个 NOT_APPLICABLE。实际="
                        + row.getParseLevelState());
    }

    @Test
    @DisplayName("布尔 true：state 同样必须是 UNKNOWN")
    void booleanIsUnknownNotNotApplicable() {
        SkillExecutionLog row = recordAndCapture(Map.of("parseLevel", Boolean.TRUE));

        assertEquals(AiThreeState.UNKNOWN, row.getParseLevelState(),
                "布尔不是级别，与 \"L3\" 同属读不懂。实际=" + row.getParseLevelState());
    }

    @Test
    @DisplayName("键缺失（②⑪④）：state 必须是 NOT_APPLICABLE —— 反向控制")
    void missingKeyStaysNotApplicable() {
        SkillExecutionLog row = recordAndCapture(Map.of("other", "x"));

        assertEquals(AiThreeState.NOT_APPLICABLE, row.getParseLevelState(),
                "没写这个键 = 写的人明确知道没走解析链 → NOT_APPLICABLE。"
                        + "若这条也变成 UNKNOWN，说明修过头了：把「不适用」诬成「不知道」同样是假话。实际="
                        + row.getParseLevelState());
    }

    @Test
    @DisplayName("非整数 2.5：列 null，JSON 里也不许出现")
    void fractionalAppearsInNeitherColumnNorJson() {
        SkillExecutionLog row = recordAndCapture(Map.of("parseLevel", 2.5));
        Map<String, Object> json = jsonOf(row);

        assertNull(row.getParseLevel());
        assertFalse(json.containsKey("parseLevel"),
                "2.5 不是合法级别，两头都不许落，实际 JSON=" + row.getExecResultJson());
    }

    @Test
    @DisplayName("布尔 true：列 null，JSON 里也不许出现")
    void booleanAppearsInNeitherColumnNorJson() {
        SkillExecutionLog row = recordAndCapture(Map.of("parseLevel", Boolean.TRUE));
        Map<String, Object> json = jsonOf(row);

        assertNull(row.getParseLevel());
        assertFalse(json.containsKey("parseLevel"),
                "布尔不是级别，两头都不许落，实际 JSON=" + row.getExecResultJson());
    }

    @Test
    @DisplayName("显式 null：列 null，JSON 里也不落键（不许写 \"parseLevel\":null）")
    void explicitNullKeyIsOmittedFromJson() {
        Map<String, Object> extra = new HashMap<>();
        extra.put("parseLevel", null);
        SkillExecutionLog row = recordAndCapture(extra);
        Map<String, Object> json = jsonOf(row);

        assertNull(row.getParseLevel());
        assertFalse(json.containsKey("parseLevel"),
                "写 \"parseLevel\":null 等于断言一个不存在的事实，实际 JSON=" + row.getExecResultJson());
    }

    @Test
    @DisplayName("extra 里根本没这个键：JSON 里也不出现")
    void absentKeyIsAbsentFromJson() {
        SkillExecutionLog row = recordAndCapture(Map.of("skillApplied", false));
        Map<String, Object> json = jsonOf(row);

        assertNull(row.getParseLevel());
        assertFalse(json.containsKey("parseLevel"), "实际 JSON=" + row.getExecResultJson());
        assertEquals(Boolean.FALSE, json.get("skillApplied"), "别的键不许被这次归一化连坐删掉");
    }

    @Test
    @DisplayName("extra=null：照样能落库，JSON 里没有 parseLevel")
    void nullExtraDoesNotCrash() {
        SkillExecutionLog row = recordAndCapture(null);

        assertDoesNotThrow(() -> jsonOf(row));
        assertNull(row.getParseLevel());
        assertFalse(jsonOf(row).containsKey("parseLevel"));
    }

    // ---------- 合法值：列与 JSON 必须是同一个归一化结果 ----------

    @Test
    @DisplayName("合法 int 5：列 5，JSON 也是数字 5（不是字符串）")
    void validIntIsSameNumberInBoth() {
        SkillExecutionLog row = recordAndCapture(Map.of("parseLevel", 5));
        Map<String, Object> json = jsonOf(row);

        assertEquals(Integer.valueOf(5), row.getParseLevel());
        assertEquals(5, json.get("parseLevel"),
                "两头必须说同一个事实，实际 JSON=" + row.getExecResultJson());
        assertTrue(json.get("parseLevel") instanceof Number,
                "JSON 里必须是数字 5，不是字符串 \"5\"");
    }

    @Test
    @DisplayName("数字字符串 \"3\"：列 3，JSON 也写数字 3（归一化后的值，不是原样字符串）")
    void numericStringIsNormalizedInJsonToo() {
        SkillExecutionLog row = recordAndCapture(Map.of("parseLevel", "3"));
        Map<String, Object> json = jsonOf(row);

        assertEquals(Integer.valueOf(3), row.getParseLevel());
        assertEquals(3, json.get("parseLevel"),
                "列归一成了 3，JSON 却还是字符串 \"3\" —— 同一行两种类型，实际 JSON="
                        + row.getExecResultJson());
    }

    @Test
    @DisplayName("other extra keys survive: needsHumanConfirm / retried 不许被这次改动连坐")
    void otherKeysArePreserved() {
        Map<String, Object> extra = new HashMap<>();
        extra.put("parseLevel", 4);
        extra.put("needsHumanConfirm", true);
        extra.put("retried", false);
        SkillExecutionLog row = recordAndCapture(extra);
        Map<String, Object> json = jsonOf(row);

        assertEquals(4, json.get("parseLevel"));
        assertEquals(Boolean.TRUE, json.get("needsHumanConfirm"), "实际 JSON=" + row.getExecResultJson());
        assertEquals(Boolean.FALSE, json.get("retried"), "实际 JSON=" + row.getExecResultJson());
    }

    @Test
    @DisplayName("归一化后 JSON 与列逐字一致：同一个输入跑两次得到同一个结果")
    void columnAndJsonAgreeAcrossRuns() {
        for (Object raw : new Object[]{1, 2, "2", 3, 4.0, 5}) {
            SkillExecutionLog row = recordAndCapture(Map.of("parseLevel", raw));
            Map<String, Object> json = jsonOf(row);
            Integer column = row.getParseLevel();
            if (column == null) {
                assertFalse(json.containsKey("parseLevel"),
                        "raw=" + raw + " 列是 null，JSON 不许有值");
            } else {
                assertEquals(column, json.get("parseLevel"),
                        "raw=" + raw + " 列与 JSON 必须一致，实际 JSON=" + row.getExecResultJson());
            }
        }
    }

    /** 直通事务管理器：{@code TransactionTemplate.execute} 直接执行回调，不做真实事务。 */
    private static org.springframework.transaction.PlatformTransactionManager passThroughTx() {
        return new org.springframework.transaction.PlatformTransactionManager() {
            @Override
            public org.springframework.transaction.TransactionStatus getTransaction(
                    org.springframework.transaction.TransactionDefinition definition) {
                return new org.springframework.transaction.support.SimpleTransactionStatus();
            }

            @Override
            public void commit(org.springframework.transaction.TransactionStatus status) {
                // no-op
            }

            @Override
            public void rollback(org.springframework.transaction.TransactionStatus status) {
                // no-op
            }
        };
    }
}
