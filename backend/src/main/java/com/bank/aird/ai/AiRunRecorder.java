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
    /**
     * 执行状态：<b>不知道</b>——写入方没给「要不要人工确认」这个结论（今天由
     * {@code ParseQualityRecorder#statusOf} 在 {@code needsHumanConfirm} 为 null 时写）。
     *
     * <p>这一档原先只存在于 {@code ParseQualityRecorder}，本表与 {@code SkillExecutionLog.execStatus}
     * 的取值文档都不知道它。漏登记不是文档洁癖：读侧 {@code AiRunQueryService} 用<b>黑名单</b>跳过
     * 「不算数的留痕」（只跳 {@link #STATUS_FAILED}），所以今天 {@code UNKNOWN} 侥幸没被吞。一旦有人
     * 为了别的原因把它改成白名单（只认 SUCCESS/DEGRADED/VALIDATION_FAILED），{@code UNKNOWN} 会
     * 静默消失——静默消失比答错更糟，它连一行日志都不留。所以两边必须登记同一个值。</p>
     *
     * <p><b>不是</b> {@link #STATUS_DEGRADED}：降级说的是解析质量差，与要不要人看是两个独立事实。</p>
     * <p><b>不是</b> {@link #STATUS_FAILED}：FAILED 会被读侧整条跳过，于是这条留痕彻底消失。</p>
     */
    public static final String STATUS_UNKNOWN = "UNKNOWN";

    /** 留痕里「解析命中级别」的键名：{@code extra} 里用它传，{@code exec_result_json} 里也用它存。 */
    private static final String PARSE_LEVEL_KEY = "parseLevel";

    /** 解析级别三态（V29 {@code parse_level_state}）：取值与推导统一由 {@link AiThreeState} 给出。 */
    public static final String PARSE_STATE_APPLIED = AiThreeState.APPLIED;
    /** 该阶段根本没有解析链（②⑪ 纯文本、④ 结构化适配），写的人明确知道。 */
    public static final String PARSE_STATE_NOT_APPLICABLE = AiThreeState.NOT_APPLICABLE;
    /** 解析链跑了但没跑出级别（失败路径）。 */
    public static final String PARSE_STATE_UNKNOWN = AiThreeState.UNKNOWN;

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
        // parseLevel 早就随 extra 送到这里了（RealAiGateway 组装），原先却硬写 null：
        // 同一个方法紧接着又把这个 extra 原样塞进 execResultJson，于是「列里是 null、
        // JSON 里有值」两处打架，前端标注与 L1~L5 分布统计都被这下拖死。
        // 取不到就留 null —— 绝不默认 0：0 不是合法解析级别，落 0 等于把「没记录」
        // 伪装成「L0」，比 null 更毒（null 还能被 != null 过滤掉，0 直接污染分布）。
        //
        // 只归一化这一次：下面 execResultJson 拿到的是同一个 Integer，不再自己对
        // extra 里的原始值另做一套解释——「同一行留痕只能有一个真相」。
        Object rawParseLevel = extra == null ? null : extra.get(PARSE_LEVEL_KEY);
        Integer parseLevel = intOrNull(rawParseLevel);
        row.setParseLevel(parseLevel);
        // 解析级别三态：成功路径传 null 的（②⑪④）是写的人<b>明确知道</b>自己没走解析链
        // → NOT_APPLICABLE；失败路径的 null 是「链跑了、没跑出级别」→ UNKNOWN（见 writeFailureRow）。
        // 两条路径分开写而不是抽一个函数按值反推：同一个 null 在两处意思不同，
        // 合一就会把失败行贴成「不在这条链上」，比不写还糟。
        //
        // 归一之后还要看原始值：rawParseLevel 非 null 而 parseLevel 为 null，说明解析器
        // 给了值但读不懂（"L3"/2.5/true）——那是 UNKNOWN，不是「明确知道不适用」。
        // 只看归一值会把这一档贴成 NOT_APPLICABLE，而 AiRunQueryService 对两者的处置
        // 相反（NOT_APPLICABLE 不拦、UNKNOWN 拦），贴错就是把本该拦的行放过去。
        row.setParseLevelState(AiThreeState.parseStateOfSuccessValue(rawParseLevel, parseLevel));
        // 修复重试：解析链真算出了 retried 的调用方会把它放进 extra，这里如实落库。
        // 没放进来的（②⑪ 纯 Markdown、④ 的结构化适配分支）本来就没有解析链，
        // 也就没有「重试过没有」这个事实——不写，落库就是 NULL；绝不在这里
        // 硬写 Boolean.FALSE 冒充「我查过、确实没重试」。
        // V29 已把列改成可空（`MODIFY COLUMN retried BOOLEAN NULL`，
        // 见 db/migration/V29__ai_parse_level_state.sql），实体也去掉了 `= false` 默认值，
        // 所以「不知道」现在真的能落成 NULL，而不是被三层兜底压成 false。
        // 读侧统计（ParseQualityRecorder）必须把 NULL 排除出分母，不能当「没重试」算。
        Boolean retried = boolOrNull(extra == null ? null : extra.get("retried"));
        if (retried != null) {
            row.setRetried(retried);
        }
        row.setDegraded(STATUS_DEGRADED.equals(status));
        row.setLatencyMs((int) latency);
        row.setModelName(meta == null ? null : meta.modelName());
        row.setAiMode(meta == null || meta.mode() == null ? null : meta.mode().name());
        row.setPromptTokens(meta == null ? null : meta.promptTokens());
        row.setCompletionTokens(meta == null ? null : meta.completionTokens());
        row.setFinishReason(meta == null ? null : meta.finishReason());
        // 结束时刻与 startedAt + latencyMs 对齐：三者（startedAt/finishedAt/latencyMs）必须自洽
        row.setFinishedAt(resolveFinishedAt(startedAt, latency));
        row.setExecResultJson(JsonUtil.toJson(resultJson(assembled, extra, parseLevel)));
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
        return recordFailure(ctx, assembled, errorCode, message, latencyMs, callStartedAt, null);
    }

    /**
     * 失败留痕（带本次调用的元数据）。
     *
     * <p><b>为什么要多这个入参（v1.2 实机缺口）</b>：「调用成功、解析失败」这条路径上，
     * 上游<b>真的被调用过、真的花了钱</b>，所以模型名 / token 用量 / {@code finish_reason}
     * 都是已知事实。但旧实现一律传 {@code meta=null} 写留痕，这几列全为 null——事后算成本、
     * 查「这次到底用的哪个模型」，都缺一环。更别扭的是 Mock 模式的留痕反而是带模型名的，
     * 真实失败比 Mock 信息还少。</p>
     *
     * <p><b>为什么保留可空</b>：鉴权失败、连接失败、读超时这些压根没拿到响应，
     * 就没有 modelName/token 可言。<b>宁可留 null，也不编造</b>——留痕的价值全在"真实"。</p>
     *
     * <p>注意 {@code latencyMs} / {@code callStartedAt} 仍以显式入参为准（调用方已用
     * {@code out.latencyMs()} 量好），meta 只用来补那四列，两套时间口径不会打架。</p>
     */
    public Long recordFailure(AiCallContext ctx, PromptAssembler.Assembled assembled,
                              AiErrorCode errorCode, String message, long latencyMs,
                              Instant callStartedAt, AiRunMeta meta) {
        return recordFailure(ctx, assembled, errorCode, message, latencyMs, callStartedAt, meta, null);
    }

    /**
     * 失败留痕（带本次解析链到达的级别）。
     *
     * @param parseLevel 解析链到达的级别（{@code null} = 没走到解析，如鉴权/连接失败）
     */
    public Long recordFailure(AiCallContext ctx, PromptAssembler.Assembled assembled,
                              AiErrorCode errorCode, String message, long latencyMs,
                              Instant callStartedAt, AiRunMeta meta, Integer parseLevel) {
        try {
            return failureTx.execute(status ->
                    writeFailureRow(ctx, assembled, errorCode, message, latencyMs, callStartedAt, meta, parseLevel));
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
                                 Instant callStartedAt, AiRunMeta meta, Integer parseLevel) {
        Instant startedAt = callStartedAt != null ? callStartedAt
                : Instant.now().minusMillis(Math.max(0, latencyMs));
        SkillExecutionLog row = base(ctx, assembled, meta, startedAt);
        row.setExecStatus(STATUS_FAILED);
        row.setErrorCode(errorCode == null ? null : errorCode.name());
        // 解析失败时调用方已经知道级别（"解析级别 L5" 就写在 message 里），
        // 以前只写文案、不落列，于是列恒 null：前端「需人工确认 · L4」的级别后缀
        // 从来没显示过，ParseQualityRecorder 的 L1~L5 分布也把失败行整个滤掉
        // ——最需要看解析链退到几级的那批记录，恰好是统计里没有的那批。
        // 复用 intOrNull：取不到留 null，绝不落 0（0 不是合法级别，会把「未记录」伪装成 L0）。
        row.setParseLevel(parseLevel);
        // 失败路径的 null 是「解析链跑了、没跑出级别」→ UNKNOWN；
        // 有级别就是 APPLIED。与成功路径的 NOT_APPLICABLE 分开写：两处 null 语义不同。
        // 这里绝不能补默认值：没跑过解析 ≠ 不在这条链上。
        row.setParseLevelState(AiThreeState.parseStateOfFailure(parseLevel));
        row.setLatencyMs((int) latencyMs);
        row.setAiMode(AiMode.REAL.name());
        row.setRenderedPrompt(renderForLog(assembled));
        // 上游确实调过才会有这些值（解析失败/截断/输出非法都属于这一类）；
        // 鉴权、连接、超时类没有响应 → meta 为空 → 保持 null，不编造
        row.setPromptTokens(meta == null ? null : meta.promptTokens());
        row.setCompletionTokens(meta == null ? null : meta.completionTokens());
        row.setFinishReason(meta == null ? null : meta.finishReason());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("errorCode", errorCode == null ? null : errorCode.name());
        result.put("message", AiErrorSanitizer.sanitize(message));
        if (parseLevel != null) {
            // 只在真有值时才写：写 "parseLevel":null 会让回查方误以为「解析到了 L(null)」，
            // 与成功路径「取不到就不落这个键」保持一致。
            result.put("parseLevel", parseLevel);
        }
        if (meta != null && meta.modelName() != null) {
            result.put("modelName", meta.modelName());
        }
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
        // 「这次用的是哪条模型配置」写在 base() 里而不是分别在成功/失败两处写：
        // 两处各写一遍正是本仓反复栽的形态（V23 建了列、实体也加了字段，全仓
        // setModelConfigId 却是 0 处——载体备好没人接）。一处落列，两条路径都没得漏。
        // meta 为 null / Mock（无配置）时留 null：那是「不适用」，与「忘了写」靠 mode 区分。
        row.setModelConfigId(meta == null ? null : meta.modelConfigId());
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

    /**
     * 组装 {@code exec_result_json}。
     *
     * <p>{@code extra} 里的键原样合并，<b>唯独 {@code parseLevel} 例外</b>：它必须与
     * {@code parse_level} 列同源。列走 {@link #intOrNull} 归一化，若这里照
     * {@code putAll} 原样合并，脏值就会变成「列里是 null、JSON 里写着 {@code "L3"}」
     * ——同一行自相矛盾，比两边都没有更糟：回查的人会以为「解析到了 L3」。</p>
     *
     * <p>所以归一化只做一次（调用方算完传进来），两边用同一个 {@link Integer}；
     * 归一化后是 {@code null} 就<b>两边都不落键</b>——写 {@code "parseLevel": null}
     * 等于断言一个不存在的事实，与失败路径 {@code writeFailureRow} 的
     * {@code if (parseLevel != null) result.put(...)} 口径一致。</p>
     */
    private Map<String, Object> resultJson(PromptAssembler.Assembled assembled, Map<String, Object> extra,
                                           Integer parseLevel) {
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
        // 不论 extra 里原本有没有这个键、值是什么，一律以归一化结果为准：
        // 有真值就写归一化后的 Integer（不是原样的 "3"），没有就整个键不落。
        m.remove(PARSE_LEVEL_KEY);
        if (parseLevel != null) {
            m.put(PARSE_LEVEL_KEY, parseLevel);
        }
        return m;
    }

    /**
     * 从 {@code extra} 里取一个整数，取不到或不可信一律回 {@code null}。
     *
     * <p>容忍 {@link Integer} 及其它整数值的 {@link Number}、以及能解析成整数的字符串
     * （{@code "3"}）。小数、布尔、集合、{@code "L3"}、空白串都不猜，一律 {@code null}
     * ——宁可承认「没记录」，也不编一个调用方没说过的级别。</p>
     *
     * <p><b>绝不回 0</b>：0 不是合法解析级别，编造 0 会把「未记录」伪装成「L0」，
     * 直接污染 L1~L5 分布统计；{@code null} 至少还能被 {@code != null} 滤掉。</p>
     */
    private static Integer intOrNull(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number number) {
            // 离散量：只接受整数值。2.5 截断成 2 就是在编造。
            double value = number.doubleValue();
            if (Double.isNaN(value) || Double.isInfinite(value) || value != Math.rint(value)) {
                return null;
            }
            if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                return null;
            }
            return (int) value;
        }
        if (raw instanceof CharSequence text) {
            String trimmed = text.toString().trim();
            if (trimmed.isEmpty()) {
                return null;
            }
            try {
                return Integer.valueOf(trimmed);
            } catch (NumberFormatException notANumber) {
                return null;
            }
        }
        return null;
    }

    /**
     * 从 {@code extra} 里取一个布尔，取不到或不可信一律回 {@code null}。
     *
     * <p>与 {@link #intOrNull} 同一套纪律：只认真布尔（以及 {@code "true"}/{@code "false"}
     * 这种字面串），其它一律 {@code null}——「不知道」是一个必须能被表达的状态，
     * 被 {@code Boolean.FALSE} 吃掉之后就再也分不清「查过、没重试」和「根本没这条链」。</p>
     */
    private static Boolean boolOrNull(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Boolean value) {
            return value;
        }
        if (raw instanceof CharSequence text) {
            String trimmed = text.toString().trim();
            if ("true".equalsIgnoreCase(trimmed)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(trimmed)) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    /** 演示播种是否应写留痕。 */
    public boolean seedRecordingEnabled() {
        return seedRecordAiLog;
    }
}
