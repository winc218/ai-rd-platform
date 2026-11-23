package com.bank.aird.ai;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.repository.SkillExecutionLogRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 留痕 {@code parse_level} 列必须与 {@code extra} 里的解析级别一致。
 *
 * <p><b>缺陷</b>：{@code AiRunRecorder.recordSuccess} 里是硬写 {@code row.setParseLevel(null)}，
 * 而同一个方法随后 {@code setExecResultJson(JsonUtil.toJson(resultJson(assembled, extra)))}，
 * {@code extra} 里明明带着 {@code parseLevel}（{@code RealAiGateway} 的第 5 个调用点组装）。
 * 也就是说<b>值已经走到记录器门口，只是没人把它写进那一列</b>。</p>
 *
 * <p><b>后果</b>（都是实测过的真实现象，不是推测）：</p>
 * <ul>
 *   <li>{@code GET /api/v1/ai/executions/{id}} 的 {@code parseLevel} 恒为 null，
 *       而同一响应里 {@code needsHumanConfirm} 却有值——同一个 {@code extra} 被部分采信；</li>
 *   <li>前端 {@code useHumanConfirmFlag} 用这个字段给「需人工确认」标注补上 {@code · L4}，
 *       现在只能显示「需人工确认」而永远显示不出级别；</li>
 *   <li>{@code ParseQualityRecorder.stats()} 第一步就 {@code filter(parseLevel != null)}，
 *       于是「L1~L5 分布 / 重试率 / L1L2 占比」这套可观测能力是死的。</li>
 * </ul>
 *
 * <p><b>不许用 0 代替「没记录」</b>：0 不是合法的解析级别，落 0 会把「未记录」伪装成「L0」，
 * 比留 null 更糟——null 至少能被 {@code != null} 过滤掉，0 会直接污染分布统计。</p>
 *
 * <p><b>本类断言的是落库实体</b>（{@code SkillExecutionLogRepository.save} 捕获到的行），
 * 不是 {@code extra} 那个 map——后者本来就是对的，断言它会得到假的绿。</p>
 */
class AiRunRecorderParseLevelTest {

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

    @Test
    @DisplayName("成功留痕的 parseLevel 与 extra 一致")
    void successLogCarriesParseLevelFromExtra() {
        SkillExecutionLog row = recordAndCapture(Map.of("parseLevel", 2));

        assertEquals(Integer.valueOf(2), row.getParseLevel(),
                "extra 里带着 parseLevel=2，却落库成 null —— 值到了门口没进列");
    }

    @Test
    @DisplayName("没有 parseLevel 时保持 null，不许是 0")
    void missingParseLevelStaysNullNotZero() {
        // MockAiGateway 真实传的就是这个（它本来就没有解析质量可言）
        SkillExecutionLog row = recordAndCapture(Map.of("skillApplied", false));

        assertNull(row.getParseLevel(), "没记录就是 null；落 0 会把「未记录」伪装成「L0」");
    }

    // ---------- 修复重试 retried（A3：同一个「值算出来了没人接」的形状） ----------

    @Test
    @DisplayName("成功留痕的 retried 必须来自 extra：解析链重试过就是 true")
    void successLogCarriesRetriedFromExtra() {
        SkillExecutionLog row = recordAndCapture(Map.of("parseLevel", 2, "retried", true));

        assertEquals(Boolean.TRUE, row.getRetried(),
                "解析链退到 L2 并重试过一次，这里却落 false——同一个事实两处口径");
    }

    @Test
    @DisplayName("retried 不编造：extra 里没有就是不知道，落库是 NULL（不是「查过、没重试」）")
    void missingRetriedIsNotRecordedAsKnowledge() {
        // V29 之后这条断言反过来了。改动前锁的是「实体默认值兜成 false」——
        // 那正是把「不知道」伪装成「答否」。现在列可空、实体无默认值，
        // 记录器不写，落库就该是 NULL，且只有真拿到 retried 的调用方才会写。
        SkillExecutionLog row = recordAndCapture(Map.of("parseLevel", 1));

        assertNull(row.getRetried(),
                "extra 里没有 retried → 必须落 NULL；写成 false 就是替调用方答了一个它没说的话");
    }

    @Test
    @DisplayName("retried 的脏值不猜：只有真布尔与 true/false 字面串算数")
    void retriedDirtyValuesDoNotFabricate() {
        assertEquals(Boolean.TRUE,
                recordAndCapture(Map.of("retried", "true")).getRetried(), "字面串 true 可接受");
        assertEquals(Boolean.FALSE,
                recordAndCapture(Map.of("retried", "false")).getRetried(), "字面串 false 可接受");
        // 脏值不猜：这些既不是布尔也不是 true/false 字面串 → NULL（不知道），
        // 不是 false。以前的断言写成 Boolean.FALSE，等于「猜不出就当没重试」，
        // 那和把脏数据当结论是同一种错，只是方向偏保守。
        assertNull(recordAndCapture(Map.of("retried", "yes")).getRetried(),
                "yes 不是布尔 → NULL，不猜成 false 也不猜成 true");
        assertNull(recordAndCapture(Map.of("retried", 1)).getRetried(),
                "数字 1 不是布尔 → NULL，不猜成 true");
    }

    @Test
    @DisplayName("extra=null 时保持 null")
    void nullExtraStaysNull() {
        SkillExecutionLog row = recordAndCapture(null);

        assertNull(row.getParseLevel());
    }

    @Test
    @DisplayName("脏值不崩也不编造：\"L3\" / null / 空串 一律 null")
    void dirtyValuesDoNotCrashAndDoNotFabricate() {
        assertNull(recordAndCapture(Map.of("parseLevel", "L3")).getParseLevel(),
                "字符串 \"L3\" 不是数字，不能猜成 3");

        Map<String, Object> explicitNull = new HashMap<>();
        explicitNull.put("parseLevel", null);
        assertNull(recordAndCapture(explicitNull).getParseLevel());

        assertNull(recordAndCapture(Map.of("parseLevel", "  ")).getParseLevel(), "空白串不是数字");
    }

    @Test
    @DisplayName("数字字符串按数字落库（容忍 Number / 数字串）")
    void numericStringIsAccepted() {
        SkillExecutionLog row = recordAndCapture(Map.of("parseLevel", "3"));

        assertEquals(Integer.valueOf(3), row.getParseLevel(), "数字串是可信输入，不该丢");
    }

    @Test
    @DisplayName("非整数不落库：2.5 截断成 2 等于编造")
    void fractionalIsRejected() {
        assertNull(recordAndCapture(Map.of("parseLevel", 2.5)).getParseLevel(),
                "解析级别是离散的，截断成 2 就是在编造一个调用方没说过的级别");
    }

    @Test
    @DisplayName("parseLevel 落库后，execResultJson 里那一份仍然一致")
    void bothColumnAndResultJsonAgree() {
        SkillExecutionLog row = recordAndCapture(Map.of("parseLevel", 5));

        assertEquals(Integer.valueOf(5), row.getParseLevel());
        assertNotNull(row.getExecResultJson());
        // execResultJson 本来就会带上 extra，这里确认两条通路不打架
        assertTrue(row.getExecResultJson().contains("\"parseLevel\":5"),
                "落库列与 exec_result_json 必须说的是同一个事实，实际=" + row.getExecResultJson());
    }

    @Test
    @DisplayName("各种非数字类型都不崩也不编造：布尔 / 列表 / 嵌套 map")
    void nonNumericTypesDoNotCrashAndDoNotFabricate() {
        // 注：故意不塞不可序列化的对象（如 new Object()）——那会让 JsonUtil.toJson 在
        // resultJson 序列化阶段就炸，与 parseLevel 无关，是 extra 整体的另一件事。
        assertNull(recordAndCapture(Map.of("parseLevel", Boolean.TRUE)).getParseLevel(),
                "true 不能猜成 1");
        assertNull(recordAndCapture(Map.of("parseLevel", java.util.List.of(1, 2))).getParseLevel(),
                "列表不是级别");
        assertNull(recordAndCapture(Map.of("parseLevel", Map.of("level", 3))).getParseLevel(),
                "嵌套 map 不是级别");
        assertDoesNotThrow(() -> recordAndCapture(Map.of("parseLevel", Boolean.FALSE)));
    }

    // ---------- 失败留痕的 parseLevel（v1.2 终验补漏） ----------

    /**
     * 跑一次失败留痕并返回落库那一行。
     *
     * <p>与 {@link #recordAndCapture}（成功路径）分开写：失败路径走的是
     * {@code REQUIRES_NEW} 独立事务里的 {@code writeFailureRow}，是另一条写入通路，
     * 成功路径绿了不能代表它也绿。</p>
     */
    private SkillExecutionLog recordFailureAndCapture(Integer parseLevel) {
        SkillExecutionLog[] captured = new SkillExecutionLog[1];
        when(repo.save(any(SkillExecutionLog.class))).thenAnswer(inv -> {
            captured[0] = inv.getArgument(0);
            return inv.getArgument(0);
        });
        recorder.recordFailure(ctx(), null, AiErrorCode.AI_OUTPUT_INVALID, "模型输出无法解析",
                1200L, Instant.now().minusMillis(1200), realMeta(), parseLevel);
        assertNotNull(captured[0], "失败留痕必须落库");
        return captured[0];
    }

    @Test
    @DisplayName("失败留痕的 parseLevel 必须落库：调用方已经从解析结果里拿到了级别")
    void failureLogCarriesParseLevel() {
        SkillExecutionLog row = recordFailureAndCapture(5);

        assertEquals(Integer.valueOf(5), row.getParseLevel(),
                "失败文案里都写着「解析级别 L5」了，列里却是 null —— 同一个事实两处口径");
    }

    @Test
    @DisplayName("失败留痕不编造：调用方不知道级别时留 null，绝不落 0")
    void failureLogKeepsNullWhenUnknown() {
        SkillExecutionLog row = recordFailureAndCapture(null);

        assertNull(row.getParseLevel(), "鉴权/连接类失败压根没走到解析，没有级别可记");
    }

    @Test
    @DisplayName("失败留痕的 parseLevel 与 execResultJson 说的是同一个事实")
    void failureLogColumnAndResultJsonAgree() {
        SkillExecutionLog row = recordFailureAndCapture(4);

        assertEquals(Integer.valueOf(4), row.getParseLevel());
        assertNotNull(row.getExecResultJson());
        assertTrue(row.getExecResultJson().contains("\"parseLevel\":4"),
                "落库列与 exec_result_json 必须一致，实际=" + row.getExecResultJson());
    }

    @Test
    @DisplayName("失败留痕的级别入参是 Integer：null 照写（不编造），越界值不崩")
    void failureLogToleratesNullAndOutOfRange() {
        assertNull(recordFailureAndCapture(null).getParseLevel(),
                "鉴权/连接类失败没走到解析，调用方传 null，落库也必须是 null");

        // 入参是 Integer，脏值（"L3"/2.5/布尔）在这一层已经不可能出现，
        // 所以这里不重复测「脏值」——那类用例属于成功路径的 intOrNull。
        // 越界值不在这里校验：级别只有 L1~L5 是 ResilientJsonParser 的职责，
        // 记录器只负责如实记，不负责替它改数。
        assertDoesNotThrow(() -> recordFailureAndCapture(6));
    }

    /** R7 用的直通事务管理器：{@code TransactionTemplate.execute} 直接执行回调，不做真实事务。 */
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
