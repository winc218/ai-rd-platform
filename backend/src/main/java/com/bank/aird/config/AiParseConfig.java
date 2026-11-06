package com.bank.aird.config;

import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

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
            String raw = environment.getProperty("app.ai.parse.max-retries." + stage.trim());
            if (raw != null && !raw.isBlank()) {
                try {
                    int v = Integer.parseInt(raw.trim());
                    if (v >= 0) {
                        return v;
                    }
                } catch (NumberFormatException ignored) {
                    // 非法配置 → 回退默认值
                }
            }
        }
        return Math.max(0, defaultMaxRetries);
    }
}
