package com.bank.aird.config;

import lombok.Data;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AI 结构化输出容错解析配置（对齐 07 §26 / PRD §4N.8 / #5 / #22=C）。
 *
 * <p>配置键前缀 {@code app.ai.parse.*}：</p>
 * <ul>
 *   <li>{@code app.ai.parse.max-retries.default} —— 修复重试默认上限（#22=C 默认 3）；</li>
 *   <li>{@code app.ai.parse.max-retries.{stage}} —— <b>按阶段可配</b>的重试上限（覆盖默认值）；</li>
 *   <li>{@code app.ai.parse.l4-enabled} —— 是否启用 L4 字段级正则抽取（默认 true）；</li>
 *   <li>{@code app.ai.parse.l5-human-confirm-enabled} —— L5 人工校验/补录入口开关（默认 true）；</li>
 *   <li>{@code app.ai.parse.human-confirm-min-level} —— 触发「需人工确认」的最低级别（默认 4，即 L4/L5）；</li>
 *   <li>{@code app.ai.parse.record-quality} —— 是否记录解析质量到 {@code SkillExecutionLog}（默认 true）。</li>
 * </ul>
 */
@Configuration
@Data
public class AiParseConfig {

    private static final Logger log = LoggerFactory.getLogger(AiParseConfig.class);

    /** 已经报过回退的配置键；同一条只报一次，避免每个阶段每次都刷屏。 */
    private final Set<String> warnedKeys = ConcurrentHashMap.newKeySet();

    /** 修复重试默认上限（#22=C：按阶段可配、默认 3）。 */
    @Value("${app.ai.parse.max-retries.default:3}")
    private int defaultMaxRetries = 3;

    /** 是否启用 L4 字段级正则抽取（关闭则 L3 失败直接进 L5）。 */
    @Value("${app.ai.parse.l4-enabled:true}")
    private boolean l4Enabled = true;

    /** L5 人工校验/补录入口开关（关闭则 L5 视为硬失败，调用方须 fail-closed）。 */
    @Value("${app.ai.parse.l5-human-confirm-enabled:true}")
    private boolean l5HumanConfirmEnabled = true;

    /** 触发「需人工确认」的最低级别（默认 4：L4/L5 命中即需人工确认）。 */
    @Value("${app.ai.parse.human-confirm-min-level:4}")
    private int humanConfirmMinLevel = 4;

    /** 是否记录解析质量（命中级别/是否重试/是否降级/耗时）到 {@code SkillExecutionLog}。 */
    @Value("${app.ai.parse.record-quality:true}")
    private boolean recordQuality = true;

    private final Environment environment;

    public AiParseConfig(Environment environment) {
        this.environment = environment;
    }

    /**
     * 按阶段解析修复重试上限（{@code app.ai.parse.max-retries.{stage}} &gt; 默认值）。
     *
     * @param stage 阶段键（如 {@code review} / {@code spec} / {@code feature-story} / {@code api-case}）
     * @return 该阶段生效的重试上限（恒 &ge; 0）
     */
    public int maxRetriesFor(String stage) {
        if (stage != null && !stage.isBlank()) {
            String key = "app.ai.parse.max-retries." + stage.trim();
            String raw = environment.getProperty(key);
            if (raw != null && !raw.isBlank()) {
                try {
                    int v = Integer.parseInt(raw.trim());
                    if (v >= 0) {
                        return v;
                    }
                    warnOnce(key, "值必须是 >= 0 的整数，实际是「" + raw.trim() + "」，已回退到默认值 "
                            + Math.max(0, defaultMaxRetries));
                } catch (NumberFormatException ignored) {
                    warnOnce(key, "值不是整数，实际是「" + raw.trim() + "」，已回退到默认值 "
                            + Math.max(0, defaultMaxRetries));
                }
            } else {
                // 【这里原来有过什么】这里直接 return Math.max(0, defaultMaxRetries)，一句话都不说。
                // stageKey 与 yml 键对不上（今天 STAGE_SPEC_REVIEW 就是：键算成 spec_review、
                // yml 写的是 spec-review）时，配置里配了 5 也不会生效，只会拿到默认值 3，
                // 而 3 看起来完全正常 —— 「我配了 5 没生效」与「我没配」在运行时一模一样。
                warnOnce(key, "没有配置，已回退到默认值 " + Math.max(0, defaultMaxRetries)
                        + "；若 yml 里确实写了这个阶段，检查键名是否与 stageKey 的返回值一致");
            }
        }
        return Math.max(0, defaultMaxRetries);
    }

    /**
     * 同一条配置回退只报一次。
     *
     * <p>{@link #maxRetriesFor} 在每个阶段、每次解析之前都会被调用；不限制的话
     * 一个没配的阶段会把日志刷成每秒几十行，那时这条 WARN 就等于不存在。
     * 去重按「查的那个键」算，不按阶段名算——不同阶段落到同一个键上各自报一次才是对的。
     *
     * <p>注意：这里只去重，不缓存结果。{@code environment} 在测试里可能被换掉，
     * 用 {@link ConcurrentHashMap#newKeySet()} 而不是 boolean 标记，是为了让「报过哪几条」可读、可测。
     */
    private void warnOnce(String key, String detail) {
        if (!warnedKeys.add(key)) {
            return;
        }
        log.warn("解析重试配置回退：key={}（{}）", key, detail);
    }
}
