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
                1200L, 800, 400, "stop", Instant.now().minusMillis(1200));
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
