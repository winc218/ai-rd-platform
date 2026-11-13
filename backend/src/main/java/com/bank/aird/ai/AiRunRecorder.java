package com.bank.aird.ai;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.repository.SkillExecutionLogRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 执行留痕（方案 §5.6）：<b>一次模型调用一行</b>，不是一次解析一行。
 *
 * <p>与 {@code ParseQualityRecorder} 的分工：后者历史上只记"解析质量"，v1.2 起由本类统一写
 * （一个阶段的调用既有网络又有解析），{@code ParseQualityRecorder} 退化为统计读取。</p>
 *
 * <p><b>写什么</b>：Skill 标识（id/code/version）+ 模式 + 模型 + token 两列 + finish_reason +
 * 错误码 + 耗时 + 渲染后的 prompt + 模型原文。这些都是"一眼可见真实生效"的证据链。</p>
 *
 * <p><b>不写什么</b>：key（任何形式）。{@code renderedPrompt} 只含业务数据与模板。</p>
 */
@Component
public class AiRunRecorder {

    private static final Logger log = LoggerFactory.getLogger(AiRunRecorder.class);

    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_DEGRADED = "DEGRADED";
    public static final String STATUS_HUMAN_CONFIRM = "VALIDATION_FAILED";
    public static final String STATUS_FAILED = "FAILED";

    private final SkillExecutionLogRepository repository;
    private final IdGenerator idGenerator;

    /** 失败留痕的独立事务模板（{@code REQUIRES_NEW}），见 {@link #writeFailureInNewTransaction}。 */
    private final org.springframework.transaction.support.TransactionTemplate failureTx;

    /** 演示播种是否写 AI 留痕（默认 false：否则演示库开局几百条假记录，污染"按阶段聚合成本"）。 */
    @Value("${app.demo.seed-record-ai-log:false}")
    private boolean seedRecordAiLog = false;

    public AiRunRecorder(SkillExecutionLogRepository repository, IdGenerator idGenerator,
                         org.springframework.transaction.PlatformTransactionManager txManager) {
        this.repository = repository;
        this.idGenerator = idGenerator;
        // 失败留痕必须独立事务（R7）：外层业务事务回滚时不能把它一起撤销。
        // 用 TransactionTemplate 而不是同类内 @Transactional 自调用——后者不经过 Spring 代理、注解不生效。
        this.failureTx = new org.springframework.transaction.support.TransactionTemplate(txManager);
        this.failureTx.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 成功调用（含降级/需人工确认）。 */
    public Long recordSuccess(AiCallContext ctx, PromptAssembler.Assembled assembled,
                              AiRunMeta meta, String rawOutput, String status,
                              Map<String, Object> extra) {
        long latency = meta == null ? 0 : meta.latencyMs();
        Instant startedAt = resolveStartedAt(meta, latency);
        SkillExecutionLog row = base(ctx, assembled, meta, startedAt);
        row.setStructuredOutputJson(rawOutput);
        row.setRenderedPrompt(renderForLog(assembled));
        row.setExecStatus(status == null ? STATUS_SUCCESS : status);
        row.setParseLevel(null);
        row.setRetried(Boolean.FALSE);
        row.setDegraded(STATUS_DEGRADED.equals(status));
        row.setLatencyMs((int) latency);
        row.setModelName(meta == null ? null : meta.modelName());
        row.setAiMode(meta == null || meta.mode() == null ? null : meta.mode().name());
        row.setPromptTokens(meta == null ? null : meta.promptTokens());
        row.setCompletionTokens(meta == null ? null : meta.completionTokens());
        row.setFinishReason(meta == null ? null : meta.finishReason());
        // 结束时刻与 startedAt + latencyMs 对齐：三者（startedAt/finishedAt/latencyMs）必须自洽
        row.setFinishedAt(resolveFinishedAt(startedAt, latency));
        row.setExecResultJson(JsonUtil.toJson(resultJson(assembled, extra)));
        return repository.save(row).getId();
    }

    /**
     * 失败调用（<b>也要留痕</b>：真实模式下"失败"是有价值的事实，不能只在日志里）。
     *
     * <p>留痕失败不得掩盖业务异常：这里整体 try/catch，记 WARN 后返回 null。</p>
     *
     * @param latencyMs   真实耗时（外部传入）
     * @param callStartedAt 真实调用开始时刻（可空 → 按 {@code now - latencyMs} 反推）
     */
    public Long recordFailure(AiCallContext ctx, PromptAssembler.Assembled assembled,
                              AiErrorCode errorCode, String message, long latencyMs,
                              Instant callStartedAt) {
        try {
            return failureTx.execute(status ->
                    writeFailureRow(ctx, assembled, errorCode, message, latencyMs, callStartedAt));
        } catch (RuntimeException e) {
            log.warn("AI 失败留痕写入异常（不掩盖业务异常）：{}",
                    AiErrorSanitizer.sanitize(e.getClass().getSimpleName()));
            return null;
        }
    }

    /**
     * 失败留痕的写入体：由 {@link #recordFailure} 包在 <b>独立事务</b>（{@code REQUIRES_NEW}）里执行。
     *
     * <p><b>为什么必须独立事务（v1.2 终验 R7）</b>：失败留痕的调用点几乎都位于
     * {@code @Transactional} 的业务方法内（如 {@code StageConfirmService.resubmit} →
     * {@code PipelineService.runInitialReview}）。真实调用失败后业务方法<b>向上抛异常</b>，
     * 外层事务整体回滚——若失败留痕写在同一个事务里，它会被一起撤销，表现为
     * 「503 有明确报错、日志也有，但 {@code GET /ai/executions} 返回 {@code total=0}」，
     * 事后无法排查这次失败。这正是"⑤ 卡死那次特别难查"的原因。</p>
     */
    private Long writeFailureRow(AiCallContext ctx, PromptAssembler.Assembled assembled,
                                 AiErrorCode errorCode, String message, long latencyMs,
                                 Instant callStartedAt) {
        Instant startedAt = callStartedAt != null ? callStartedAt
                : Instant.now().minusMillis(Math.max(0, latencyMs));
        SkillExecutionLog row = base(ctx, assembled, null, startedAt);
        row.setExecStatus(STATUS_FAILED);
        row.setErrorCode(errorCode == null ? null : errorCode.name());
        row.setLatencyMs((int) latencyMs);
        row.setAiMode(AiMode.REAL.name());
        row.setRenderedPrompt(renderForLog(assembled));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("errorCode", errorCode == null ? null : errorCode.name());
        result.put("message", AiErrorSanitizer.sanitize(message));
        if (assembled != null) {
            result.put("unknownVars", assembled.unknownVars());
            result.put("inputTruncated", assembled.inputTruncated());
            result.put("versionFallback", assembled.fallbackVersion());
            result.put("skillApplied", true);
        }
        row.setExecResultJson(JsonUtil.toJson(result));
        row.setFinishedAt(resolveFinishedAt(startedAt, latencyMs));
        return repository.save(row).getId();
    }

    /** 兼容旧调用（无显式开始时刻）。 */
    public Long recordFailure(AiCallContext ctx, PromptAssembler.Assembled assembled,
                              AiErrorCode errorCode, String message, long latencyMs) {
        return recordFailure(ctx, assembled, errorCode, message, latencyMs, null);
    }

    /**
     * 解析开始时刻（<b>时间语义的唯一真源</b>）。
     *
     * <p>优先用 meta 携带的真实调用开始时刻；缺失时按 {@code now - latency} 反向推算，
     * 而不是用 {@code now()}——后者会让一次 22 秒的调用看起来只花了 1 毫秒（真实事故：
     * {@code startedAt/finishedAt} 只差 1ms 而 {@code latencyMs=22566}，三者互相矛盾）。</p>
     */
    private Instant resolveStartedAt(AiRunMeta meta, long latencyMs) {
        if (meta != null && meta.startedAt() != null) {
            return meta.startedAt();
        }
        return Instant.now().minusMillis(Math.max(0, latencyMs));
    }

    /** 结束时刻：绝不早于 {@code startedAt + latency}（防时钟回拨/精度问题）。 */
    private Instant resolveFinishedAt(Instant startedAt, long latencyMs) {
        Instant byLatency = startedAt.plusMillis(Math.max(0, latencyMs));
        Instant now = Instant.now();
        return now.isBefore(byLatency) ? byLatency : now;
    }

    /**
     * 留痕基础行。
     *
     * @param startedAt <b>真实调用开始时刻</b>；由调用方经 {@link #resolveStartedAt} 得到，
     *                  不再在这里取 {@code now()}（那会让 22 秒的调用看起来只花 1 毫秒）
     */
    private SkillExecutionLog base(AiCallContext ctx, PromptAssembler.Assembled assembled,
                                   AiRunMeta meta, Instant startedAt) {
        SkillExecutionLog row = new SkillExecutionLog();
        row.setId(idGenerator.nextId());
        row.setRequirementId(ctx == null ? null : ctx.requirementId());
        row.setStage(ctx == null || ctx.skillStage() == null ? null : ctx.skillStage().name());
        row.setRound(ctx == null ? 0 : ctx.round());
        if (assembled != null) {
            row.setSkillId(assembled.skillId());
            row.setSkillVersionId(assembled.skillVersionId());
        }
        row.setStartedAt(startedAt);
        if (meta != null) {
            row.setModelName(meta.modelName());
        }
        return row;
    }

    /** 留痕里的 prompt：截断到合理长度（完整 prompt 可能很大），但保留输入块标记便于排障。 */
    private String renderForLog(PromptAssembler.Assembled assembled) {
        if (assembled == null) {
            return null;
        }
        String full = assembled.systemPrompt() + "\n\n---USER---\n" + assembled.userContent();
        int max = 20000;
        return full.length() <= max ? full : full.substring(0, max) + "…[truncated]";
    }

    private Map<String, Object> resultJson(PromptAssembler.Assembled assembled, Map<String, Object> extra) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (assembled != null) {
            m.put("skillCode", assembled.skillCode());
            m.put("skillVersion", assembled.skillVersion());
            m.put("versionFallback", assembled.fallbackVersion());
            m.put("unknownVars", assembled.unknownVars());
            m.put("inputTruncated", assembled.inputTruncated());
            m.put("skillApplied", true);
        }
        if (extra != null) {
            m.putAll(extra);
        }
        return m;
    }

    /** 演示播种是否应写留痕。 */
    public boolean seedRecordingEnabled() {
        return seedRecordAiLog;
    }
}
