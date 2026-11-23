package com.bank.aird.ai;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.repository.SkillExecutionLogRepository;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 留痕时间语义回归（测试在真实链路发现的缺陷：{@code startedAt} 与 {@code finishedAt} 只差 1ms，
 * 而 {@code latencyMs} 是 22566ms，三者互相矛盾）。
 *
 * <p>根因：{@code base()} 在<b>留痕写入时</b>才 {@code setStartedAt(now())}，记录的其实是
 * "开始写日志的时刻"，不是"调用开始的时刻"。后果是任何按 {@code started_at}/{@code finished_at}
 * 做的耗时分析都是废数据，H3 判据也会被误导。</p>
 *
 * <p>修复后必须满足：{@code finishedAt - startedAt ≈ latencyMs}，且 {@code finishedAt > startedAt}。</p>
 */
class AiRunRecorderTimeSemanticsTest {

    private final SkillExecutionLogRepository repo = mock(SkillExecutionLogRepository.class);
    /**
     * R7：失败留痕改用独立事务（REQUIRES_NEW）。单测里给一个直通事务管理器，
     * 让 {@code failureTx.execute(...)} 立即执行回调（等价于无事务，不影响本类要验的时间语义）。
     */
    private final AiRunRecorder recorder = new AiRunRecorder(repo, new IdGenerator(), passThroughTx());

    private AiCallContext ctx() {
        return AiCallContext.of(SkillStageEnum.SPEC_GENERATE, MergedStageEnum.SPEC_GENERATE, 1001L);
    }

    /** 捕获写入的留痕行。 */
    private SkillExecutionLog captureOnSave() {
        final SkillExecutionLog[] holder = new SkillExecutionLog[1];
        when(repo.save(any(SkillExecutionLog.class))).thenAnswer(inv -> {
            holder[0] = inv.getArgument(0);
            return inv.getArgument(0);
        });
        return null;
    }

    @Test
    void finishedAtMatchesStartedAtPlusLatencyForShortCall() {
        SkillExecutionLog[] captured = new SkillExecutionLog[1];
        when(repo.save(any(SkillExecutionLog.class))).thenAnswer(inv -> {
            captured[0] = inv.getArgument(0);
            return inv.getArgument(0);
        });

        // 模拟一次 200ms 的调用
        Instant callStart = Instant.now().minusMillis(200);
        AiRunMeta meta = new AiRunMeta(null, AiMode.REAL, "deepseek-flash", "spec_writing", "1.0.0",
                200L, 100, 50, "stop", callStart, null);

        recorder.recordSuccess(ctx(), null, meta, "输出", AiRunRecorder.STATUS_SUCCESS, Map.of());

        SkillExecutionLog row = captured[0];
        assertNotNull(row);
        assertEquals(callStart, row.getStartedAt(), "startedAt 必须用真实调用开始时刻");
        long span = Duration.between(row.getStartedAt(), row.getFinishedAt()).toMillis();
        assertTrue(span >= 200, "finishedAt - startedAt 必须 ≥ latency，实际=" + span);
        assertTrue(span <= 300, "允许 ±100ms 误差（写库/调度开销），实际=" + span);
        assertTrue(row.getFinishedAt().isAfter(row.getStartedAt()), "finishedAt 必须晚于 startedAt");
    }

    @Test
    void longCallSpanIsNotOneMillisecond() {
        SkillExecutionLog[] captured = new SkillExecutionLog[1];
        when(repo.save(any(SkillExecutionLog.class))).thenAnswer(inv -> {
            captured[0] = inv.getArgument(0);
            return inv.getArgument(0);
        });

        // 复现真实事故：latencyMs=22566（22.5 秒）
        Instant callStart = Instant.now().minusMillis(22566);
        AiRunMeta meta = new AiRunMeta(null, AiMode.REAL, "deepseek-flash", "spec_writing", "1.0.0",
                22566L, 3120, 2870, "stop", callStart, null);

        recorder.recordSuccess(ctx(), null, meta, "长输出", AiRunRecorder.STATUS_SUCCESS, Map.of());

        SkillExecutionLog row = captured[0];
        long span = Duration.between(row.getStartedAt(), row.getFinishedAt()).toMillis();
        assertTrue(span >= 22000,
                "22.5 秒的调用，时间戳跨度必须 ≥22000ms，不能是 1ms（原缺陷），实际=" + span);
        assertEquals(22566L, row.getLatencyMs().longValue());
    }

    @Test
    void missingStartedAtFallsBackToNowMinusLatency() {
        SkillExecutionLog[] captured = new SkillExecutionLog[1];
        when(repo.save(any(SkillExecutionLog.class))).thenAnswer(inv -> {
            captured[0] = inv.getArgument(0);
            return inv.getArgument(0);
        });

        AiRunMeta meta = new AiRunMeta(null, AiMode.REAL, "m", null, null,
                5000L, null, null, "stop", null, null);   // startedAt 缺失

        recorder.recordSuccess(ctx(), null, meta, "x", AiRunRecorder.STATUS_SUCCESS, Map.of());

        long span = Duration.between(captured[0].getStartedAt(), captured[0].getFinishedAt()).toMillis();
        assertTrue(span >= 5000, "缺失开始时刻时按 now-latency 反推，跨度不应塌成 0，实际=" + span);
    }

    @Test
    void failurePathAlsoUsesRealCallStart() {
        SkillExecutionLog[] captured = new SkillExecutionLog[1];
        when(repo.save(any(SkillExecutionLog.class))).thenAnswer(inv -> {
            captured[0] = inv.getArgument(0);
            return inv.getArgument(0);
        });

        Instant callStart = Instant.now().minusMillis(3000);
        recorder.recordFailure(ctx(), null, AiErrorCode.AI_TIMEOUT, "超时", 3000L, callStart);

        SkillExecutionLog row = captured[0];
        assertEquals(callStart, row.getStartedAt());
        long span = Duration.between(row.getStartedAt(), row.getFinishedAt()).toMillis();
        assertTrue(span >= 3000, "失败路径同样要自洽，实际=" + span);
        assertEquals(AiRunRecorder.STATUS_FAILED, row.getExecStatus());
    }

    @Test
    void mockMetaCarriesStartedAt() {
        AiRunMeta meta = AiRunMeta.mock("mock-model", 120);
        assertNotNull(meta.startedAt(), "Mock 也要带开始时刻，否则留痕时间同样不可信");
        assertEquals(120, meta.latencyMs());
    }

    /**
     * v1.2 final15：失败留痕必须能带上「上游确实花过钱」的四列。
     *
     * <p>旧实现一律 {@code meta=null}，于是「调用成功、解析失败」这条路径的留痕里
     * {@code modelName / promptTokens / completionTokens / finishReason} 全是 null——
     * 事后算成本、查这次到底用的哪个模型，都缺一环。修复后必须落值。</p>
     */
    @Test
    void failurePathWithMetaWritesModelAndTokenColumns() {
        SkillExecutionLog[] captured = new SkillExecutionLog[1];
        when(repo.save(any(SkillExecutionLog.class))).thenAnswer(inv -> {
            captured[0] = inv.getArgument(0);
            return inv.getArgument(0);
        });

        Instant callStart = Instant.now().minusMillis(1500);
        AiRunMeta meta = new AiRunMeta(null, AiMode.REAL, "deepseek-flash", "skill", "1.0.0",
                1500L, 3210, 980, "length", callStart, null);

        recorder.recordFailure(ctx(), null, AiErrorCode.AI_OUTPUT_INVALID, "解析失败", 1500L, callStart, meta);

        SkillExecutionLog row = captured[0];
        assertEquals("deepseek-flash", row.getModelName(), "模型名要落库，否则无从核算成本");
        assertEquals(3210, row.getPromptTokens().intValue());
        assertEquals(980, row.getCompletionTokens().intValue());
        assertEquals("length", row.getFinishReason(), "finish_reason 是判断截断的关键证据");
        assertEquals(AiRunRecorder.STATUS_FAILED, row.getExecStatus());
    }

    /**
     * 反过来也必须成立：没拿到响应的失败（鉴权、连接、超时）保持 null，<b>不编造</b>。
     */
    @Test
    void failurePathWithoutMetaLeavesColumnsNull() {
        SkillExecutionLog[] captured = new SkillExecutionLog[1];
        when(repo.save(any(SkillExecutionLog.class))).thenAnswer(inv -> {
            captured[0] = inv.getArgument(0);
            return inv.getArgument(0);
        });

        recorder.recordFailure(ctx(), null, AiErrorCode.AI_AUTH, "鉴权失败", 30L, Instant.now());

        SkillExecutionLog row = captured[0];
        assertNull(row.getModelName(), "没拿到响应就不能有模型名");
        assertNull(row.getPromptTokens());
        assertNull(row.getCompletionTokens());
        assertNull(row.getFinishReason());
        assertEquals(AiRunRecorder.STATUS_FAILED, row.getExecStatus());
    }

    @Test
    void aiResponseFinishedAtAlignsWithLatency() {
        Instant start = Instant.now().minusMillis(1626);
        AiResponse resp = new AiResponse("ok", 10, 5, "stop", "id", "deepseek-flash",
                200, 1626L, start, null);
        assertNotNull(resp.finishedAt());
        long span = Duration.between(resp.startedAt(), resp.finishedAt()).toMillis();
        assertEquals(1626L, span, "AiResponse 的结束时刻 = 开始 + latency");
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
