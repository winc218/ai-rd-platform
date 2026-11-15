package com.bank.aird.service.parse;

import com.bank.aird.config.AiParseConfig;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;

/**
 * 各阶段 AI 结构化输出接入门面（对齐 07 §26.1 / §26.4 / §26.6）。
 *
 * <p>把 <b>Prompt 强化 → L1~L5 解析链 → 修复重试（错误回喂模型，按阶段可配 #22=C）→ 质量标记</b>
 * 组装为一次调用，供各阶段（需求评审、需规生成、特性/用户故事、测试案例、接口案例、档案草拟、
 * 仓库/模块推测）统一接入，<b>替换原有单一 parse</b>。</p>
 *
 * <p><b>L4/L5 可被上层识别</b>：{@link StageParseResult#needsHumanConfirm()} 为 {@code true} 时，
 * 前端标「⚠️ 需人工确认」；人工未确认前该阶段成果<b>不得自动推进下游</b>（复用 {@code StageConfirmService}）。</p>
 */
@Service
public class AiStructuredOutputService {

    private static final Logger log = LoggerFactory.getLogger(AiStructuredOutputService.class);

    // ---------- 阶段标识（对齐 §26.6 各阶段） ----------
    public static final String STAGE_REQ_REVIEW = "REQUIREMENT_REVIEW";
    public static final String STAGE_SPEC_GENERATE = "SPEC_GENERATE";
    /** v1.2 新增：③ 需规预评审（AI 出预评审意见，人工仍拍板）。 */
    public static final String STAGE_SPEC_REVIEW = "SPEC_REVIEW";
    public static final String STAGE_FEATURE_STORY = "FEATURE_STORY";
    public static final String STAGE_CODE_GEN_REVIEW = "CODE_GEN_REVIEW";
    public static final String STAGE_UNIT_TEST = "UNIT_TEST_VERIFY";
    public static final String STAGE_API_CASE = "API_CASE_TEST";
    public static final String STAGE_REPO_PROFILE = "REPO_PROFILE_DRAFT";
    public static final String STAGE_REPO_SCOPE = "REPO_SCOPE_RESOLVE";

    private final ResilientJsonParser parser;
    private final ParseQualityRecorder qualityRecorder;
    private final AiPromptEnhancer promptEnhancer;
    private final AiParseConfig config;
    /**
     * 绑定用 mapper，<b>与 {@code ResilientJsonParser} 里那个是两个实例</b>。
     *
     * <p>两处都必须容忍未知字段，否则会出现自相矛盾的组合：解析链判「L1 直接解析成立」，
     * 绑定却抛 {@code UnrecognizedPropertyException} 被 {@link #bind} 吞成 null → 上层看到
     * L5 → 502。④ 特性故事就踩在这条缝里（它在 {@code AiStagePolicy.REAL_STAGES} 内，
     * 且平台 schema 是扁平数组，不走 {@code SkillOutputAdapter} 的结构适配）。</p>
     *
     * <p>未知字段在业务上是常态——模型普遍会比契约多给字段（SKILL 自己就要求给
     * {@code assumptions}/{@code alternatives}）。因此不启用 {@code FAIL_ON_UNKNOWN_PROPERTIES}，
     * 也不用 {@code @JsonIgnoreProperties} 逐个给 record 打补丁：出入口各一处，影响面最小。</p>
     */
    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public AiStructuredOutputService(ResilientJsonParser parser,
                                     ParseQualityRecorder qualityRecorder,
                                     AiPromptEnhancer promptEnhancer,
                                     AiParseConfig config) {
        this.parser = parser;
        this.qualityRecorder = qualityRecorder;
        this.promptEnhancer = promptEnhancer;
        this.config = config;
    }

    /** 接入点（无重试回调；Mock 网关默认路径）。 */
    public <T> StageParseResult<T> parseStage(String stage, Long requirementId, String modelName,
                                              String rawAiOutput, Class<T> target) {
        return parseStage(stage, requirementId, modelName, rawAiOutput, target, null);
    }

    /**
     * 接入点（含修复重试回调）。
     *
     * <p>解析链降至 L5（未解决）且提供 {@code reinvoker} 时，将错误信息回喂模型重试，
     * 重试上限 = {@code app.ai.parse.max-retries.{stage}}（默认 3，#22=C）。</p>
     *
     * @param reinvoker 修复重试回调（可空 = 不重试）
     */
    public <T> StageParseResult<T> parseStage(String stage, Long requirementId, String modelName,
                                              String rawAiOutput, Class<T> target, AiReinvoker reinvoker) {
        return parseStage(stage, requirementId, modelName, rawAiOutput, target, reinvoker, true);
    }

    /**
     * 接入点（可控是否写质量留痕）。
     *
     * <p><b>为什么需要 {@code recordQuality=false}</b>：AiGateway 门面内部也要走解析链，
     * 但门面随后还会调用 {@code AiRunRecorder.recordSuccess} 写<b>完整的</b>留痕
     * （含 aiMode、token 两列、skillCode/version）。若解析链自己再写一条
     * {@link ParseQualityRecorder} 记录，同一阶段就会产生两条留痕——一条空壳
     * （aiMode=null、latencyMs=解析耗时、无 token）、一条完整，
     * 导致留痕列表出现"幽灵记录"、按阶段聚合成本时重复计算。
     *
     * <p>因此：<b>调用方自己会写完整留痕时，必须传 {@code false}。</b>
     *
     * @param recordQuality 是否写 ParseQualityRecorder 质量留痕
     */
    public <T> StageParseResult<T> parseStage(String stage, Long requirementId, String modelName,
                                              String rawAiOutput, Class<T> target, AiReinvoker reinvoker,
                                              boolean recordQuality) {
        ChainOutcome outcome = runChain(stage, rawAiOutput, target, reinvoker);
        if (recordQuality) {
            qualityRecorder.record(requirementId, stage, modelName, outcome.parsed(), outcome.retried(),
                    outcome.costMs());
        }
        T value = bind(outcome.parsed().json(), target);
        logIfNeeded(stage, outcome);
        return new StageParseResult<>(value, outcome.parsed().json(), outcome.parsed().level(),
                outcome.parsed().degraded(), outcome.parsed().needsHumanConfirm(), outcome.retried(),
                outcome.costMs());
    }

    /**
     * 列表类结构化输出接入点（特性/用户故事清单、测试案例、接口案例等数组型 Schema）。
     *
     * @param elementType 数组元素类型（用于绑定）
     */
    public <E> StageParseResult<List<E>> parseStageList(String stage, Long requirementId, String modelName,
                                                        String rawAiOutput, Class<E> elementType) {
        return parseStageList(stage, requirementId, modelName, rawAiOutput, elementType, true);
    }

    /**
     * 列表类接入点（可控是否写质量留痕）。
     *
     * @param recordQuality 是否写 ParseQualityRecorder 质量留痕；
     *                      调用方自己会写完整留痕（AiGateway 门面）时必须传 {@code false}，
     *                      理由见 {@link #parseStage(String, Long, String, String, Class, AiReinvoker, boolean)}
     */
    public <E> StageParseResult<List<E>> parseStageList(String stage, Long requirementId, String modelName,
                                                        String rawAiOutput, Class<E> elementType,
                                                        boolean recordQuality) {
        ChainOutcome outcome = runChain(stage, rawAiOutput, Object[].class, null);
        if (recordQuality) {
            qualityRecorder.record(requirementId, stage, modelName, outcome.parsed(), outcome.retried(),
                    outcome.costMs());
        }
        List<E> value = bindList(outcome.parsed().json(), elementType);
        logIfNeeded(stage, outcome);
        return new StageParseResult<>(value, outcome.parsed().json(), outcome.parsed().level(),
                outcome.parsed().degraded(), outcome.parsed().needsHumanConfirm(), outcome.retried(),
                outcome.costMs());
    }

    /** 执行解析链 + 修复重试（统一编排，返回解析结果、是否重试与耗时）。 */
    private ChainOutcome runChain(String stage, String rawAiOutput, Class<?> targetHint, AiReinvoker reinvoker) {
        long startNanos = System.nanoTime();
        int maxRetries = config.maxRetriesFor(stageKey(stage));
        String current = rawAiOutput;
        AiJsonParser.ParsedJson parsed = parser.parse(current, targetHint);
        boolean retried = false;
        int attempt = 0;
        while (parsed.level() == ResilientJsonParser.LEVEL_UNRESOLVED
                && attempt < maxRetries && reinvoker != null) {
            attempt++;
            retried = true;
            String errorHint = parser.errorHint(stage, parsed);
            String next;
            try {
                next = reinvoker.reinvoke(errorHint, attempt);
            } catch (RuntimeException e) {
                log.warn("AI 修复重试调用异常（stage={}, attempt={}）：{}", stage, attempt, e.getMessage());
                break;
            }
            if (next == null) {
                break;
            }
            current = next;
            parsed = parser.parse(current, targetHint);
        }
        long costMs = (System.nanoTime() - startNanos) / 1_000_000L;
        return new ChainOutcome(parsed, retried, costMs);
    }

    private void logIfNeeded(String stage, ChainOutcome outcome) {
        // Boolean.TRUE.equals 而不是直接进 if：needsHumanConfirm 是三态，null = 写的人没说。
        // 直接进 if 会在 null 上抛 NPE，把「没人判断」变成一次崩；而这个方法的语义只是
        // 「要不要多打一行通知」，不知道就不打，不该拦、也不该炸。
        if (Boolean.TRUE.equals(outcome.parsed().needsHumanConfirm())) {
            log.info("阶段 {} 输出需人工确认：命中 L{}（retried={}）",
                    stage, outcome.parsed().level(), outcome.retried());
        }
    }

    /** Prompt 层强化（供各阶段拼装 Prompt 时调用）。 */
    public String buildEnhancedPrompt(String basePrompt, String schemaJson, List<String> fewShotExamples) {
        return promptEnhancer.enhance(basePrompt, schemaJson, fewShotExamples);
    }

    /** 目标类型绑定（解析失败返回 {@code null}）。 */
    private <T> T bind(String json, Class<T> target) {
        if (json == null || json.isBlank() || target == null) {
            return null;
        }
        try {
            return mapper.readValue(json, target);
        } catch (Exception e) {
            return null;
        }
    }

    /** 列表绑定（解析失败返回 {@code null}）。 */
    private <E> List<E> bindList(String json, Class<E> elementType) {
        if (json == null || json.isBlank() || elementType == null) {
            return null;
        }
        try {
            List<E> value = mapper.readValue(json,
                    mapper.getTypeFactory().constructCollectionType(List.class, elementType));
            return value == null ? List.of() : value;
        } catch (Exception e) {
            return null;
        }
    }

    /** 阶段标识 → 配置键后缀（{@code app.ai.parse.max-retries.{key}}）。 */
    public String stageKey(String stage) {
        if (stage == null || stage.isBlank()) {
            return "default";
        }
        return switch (stage) {
            case STAGE_REQ_REVIEW -> "review";
            case STAGE_SPEC_GENERATE -> "spec";
            // ③ 预评审走解析链，重试上限按它自己的键来；漏了这个 case 会落到
            // default 得到 "spec_review"（下划线），getProperty 取不到 → 静默回退
            // default=3——结果对、理由错，且没有任何测试会因此变红。
            case STAGE_SPEC_REVIEW -> "spec-review";
            case STAGE_FEATURE_STORY -> "feature-story";
            case STAGE_CODE_GEN_REVIEW -> "code-gen";
            case STAGE_UNIT_TEST -> "unit-test";
            case STAGE_API_CASE -> "api-case";
            case STAGE_REPO_PROFILE -> "repo-profile";
            case STAGE_REPO_SCOPE -> "repo-scope";
            default -> stage.toLowerCase(Locale.ROOT);
        };
    }

    /**
     * 单次解析结果（含质量标记）。
     *
     * @param value             目标类型对象（L5/部分 L4 时为 {@code null}）
     * @param json              解析得到的 JSON（L5 时为 AI 原文）
     * @param level             命中降级级别 L1~L5
     * @param degraded          是否降级（L3+）
     * @param needsHumanConfirm 是否需人工确认（L4/L5）；<b>{@code Boolean} 不是 {@code boolean}</b>：
     *                          {@code null} = 写的人没说（解析链没给结论），与 {@code false}
     *                          （算了，不需要确认）是两件事。这一层原来是 {@code boolean}，
     *                          于是上游 {@code ParsedJson} 刚改成三态，到这里又被压回两态，
     *                          而且压回去的方式是<b>自动拆箱</b>——null 直接 NPE，不报错的地方
     *                          则静默取 false。三态要贯通到出口才有意义。
     * @param retried           是否发生修复重试
     * @param costMs            解析耗时（毫秒）
     */
    public record StageParseResult<T>(
            T value,
            String json,
            int level,
            boolean degraded,
            Boolean needsHumanConfirm,
            boolean retried,
            long costMs) {

        /** 是否已成功解析为目标对象。 */
        public boolean resolved() {
            return value != null;
        }
    }

    /** 解析链 + 修复重试的内部编排结果。 */
    private record ChainOutcome(AiJsonParser.ParsedJson parsed, boolean retried, long costMs) {
    }
}
