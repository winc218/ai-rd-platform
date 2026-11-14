package com.bank.aird.service.parse;

import com.bank.aird.config.AiParseConfig;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI 多级容错解析链（对齐 07 §26.3，实现 {@link AiJsonParser} 预留接口）。
 *
 * <p><b>逐级降级、命中即止</b>：</p>
 * <ul>
 *   <li><b>L1</b> 直接 {@code JSON} 解析（整体即合法 JSON）——质量 1.0（优）；</li>
 *   <li><b>L2</b> 提取 {@code ```json ... ```} 代码块 或 {@code &lt;&lt;&lt;JSON ... JSON&gt;&gt;&gt;} 分隔块后解析——0.9（良）；</li>
 *   <li><b>L3</b> 定位首个 {@code &#123;/[} 与末个 {@code &#125;/]} 截取后解析——0.7（中）；</li>
 *   <li><b>L4</b> 字段级正则抽取（针对已知 Schema 逐字段提取并组装）——0.5（中低）；</li>
 *   <li><b>L5</b> 全部失败 → 转人工校验/补录（保留 AI 原文）——0.2（低，需人工）。</li>
 * </ul>
 *
 * <p><b>质量标记</b>：{@code degraded = level &gt;= 3}；{@code needsHumanConfirm = level &gt;= humanConfirmMinLevel}（默认 L4/L5），
 * 由 {@link ParseQualityRecorder} 落库、前端标「⚠️ 需人工确认」。<b>修复重试</b>由
 * {@link AiStructuredOutputService} 编排（错误信息回喂模型，重试按阶段可配）。</p>
 */
@Service
public class ResilientJsonParser implements AiJsonParser {

    private static final Logger log = LoggerFactory.getLogger(ResilientJsonParser.class);

    /** L1 直接解析（整体即合法 JSON）。 */
    public static final int LEVEL_DIRECT = 1;
    /** L2 提取代码块/分隔符后解析。 */
    public static final int LEVEL_FENCED = 2;
    /** L3 首尾括号截取后解析。 */
    public static final int LEVEL_BRACKETED = 3;
    /** L4 字段级正则抽取。 */
    public static final int LEVEL_FIELD_REGEX = 4;
    /** L5 全部失败 → 转人工校验（保留原文）。 */
    public static final int LEVEL_UNRESOLVED = 5;

    /** Markdown 代码围栏（```json ... ``` 或 ``` ... ```）。 */
    private static final Pattern JSON_FENCE =
            Pattern.compile("```(?:json)?[ \\t]*\\r?\\n?(.*?)[ \\t]*```", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    /** 固定分隔符包裹（&lt;&lt;&lt;JSON ... JSON&gt;&gt;&gt;，对齐 §26.2 分隔符约定）。 */
    private static final Pattern ANGLE_FENCE =
            Pattern.compile("<<<[ \\t]*JSON[ \\t]*\\r?\\n?(.*?)\\r?\\n?[ \\t]*JSON[ \\t]*>>>",
                    Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private final AiParseConfig config;

    /**
     * 解析链自己的 mapper，<b>与 {@code AiStructuredOutputService} 里那个是两个实例</b>。
     *
     * <p><b>为什么必须关掉 {@code FAIL_ON_UNKNOWN_PROPERTIES}</b>：{@link #binds} 用这个 mapper
     * 判定「L1 直接解析能否成立」。裸 {@code new ObjectMapper()} 默认开启该开关，于是模型
     * 只要多给一个 schema 没声明的键（而 SKILL 恰恰要求给 {@code assumptions}/{@code alternatives}），
     * L1/L2/L3 全部判不成立，一路退到 L4 字段级正则；L4 只按 record 组件名抽取，
     * 不认识的键被丢掉，重组出的 JSON 半截，绑定「成功」但字段残缺 → {@code parseLevel=4}
     * 被当成「成功降级」放行。这是「合法输出被我们自己判残」的完整链路。</p>
     *
     * <p>改这一处就够，不需要动 Spring 全局 {@code spring.jackson}：未知字段在业务上是常态
     * （模型会比契约多给字段），而在解析链这个入口上容忍它，影响面最小且可解释。</p>
     */
    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public ResilientJsonParser(AiParseConfig config) {
        this.config = config;
    }

    @Override
    public ParsedJson parse(String rawOutput, Class<?> targetHint) {
        int level = LEVEL_UNRESOLVED;
        String json = rawOutput == null ? "" : rawOutput;

        // L1：直接解析
        if (binds(rawOutput, targetHint)) {
            level = LEVEL_DIRECT;
            json = rawOutput;
        } else {
            // L2：提取代码块 / <<<JSON ... JSON>>> 分隔块
            String fenced = extractFenced(rawOutput);
            if (binds(fenced, targetHint)) {
                level = LEVEL_FENCED;
                json = fenced;
            } else {
                // L3：首尾括号截取
                String bracketed = extractBracketed(rawOutput);
                if (binds(bracketed, targetHint)) {
                    level = LEVEL_BRACKETED;
                    json = bracketed;
                } else if (config.isL4Enabled()) {
                    // L4：字段级正则抽取（针对已知 Schema）
                    String assembled = extractByFields(rawOutput, targetHint);
                    if (binds(assembled, targetHint)) {
                        level = LEVEL_FIELD_REGEX;
                        json = assembled;
                    } else if (assembled != null) {
                        // 部分字段可辨（未完整绑定 → 仍标 L4，需人工补录）
                        level = LEVEL_FIELD_REGEX;
                        json = assembled;
                    }
                }
            }
        }

        boolean degraded = level >= LEVEL_BRACKETED;
        boolean needsHuman = needsHumanConfirm(level);
        if (level >= LEVEL_BRACKETED) {
            log.debug("AI 输出解析降级：命中 L{}（degraded={}, needsHumanConfirm={}）", level, degraded, needsHuman);
        }
        return new ParsedJson(json, level, degraded, needsHuman);
    }

    /**
     * 是否需人工确认（对齐 §26.5）：命中级别 &ge; {@code human-confirm-min-level}（默认 4）。
     *
     * <p>L5 且 {@code l5-human-confirm-enabled=false} 时返回 false —— 表示「人工校验入口关闭」，
     * 由调用方 fail-closed 处理（不得静默放行）。</p>
     */
    public boolean needsHumanConfirm(int level) {
        if (level == LEVEL_UNRESOLVED && !config.isL5HumanConfirmEnabled()) {
            return false;
        }
        return level >= config.getHumanConfirmMinLevel();
    }

    /** 解析质量权重（对齐 §26.3：L1=1.0 / L2=0.9 / L3=0.7 / L4=0.5 / L5=0.2）。 */
    public static double qualityWeight(int level) {
        return switch (level) {
            case LEVEL_DIRECT -> 1.0;
            case LEVEL_FENCED -> 0.9;
            case LEVEL_BRACKETED -> 0.7;
            case LEVEL_FIELD_REGEX -> 0.5;
            default -> 0.2;
        };
    }

    // ---------- 内部 ----------

    /** 文本能否绑定到目标类型（{@code targetHint=null} 时仅校验是否为合法 JSON）。 */
    private boolean binds(String text, Class<?> target) {
        if (text == null || text.isBlank()) {
            return false;
        }
        try {
            if (target == null) {
                mapper.readTree(text);
                return true;
            }
            mapper.readValue(text, target);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** L2：提取 Markdown 代码围栏 或 &lt;&lt;&lt;JSON ... JSON&gt;&gt;&gt; 分隔块。 */
    private String extractFenced(String raw) {
        if (raw == null) {
            return null;
        }
        Matcher angle = ANGLE_FENCE.matcher(raw);
        if (angle.find()) {
            return angle.group(1).trim();
        }
        Matcher fence = JSON_FENCE.matcher(raw);
        if (fence.find()) {
            return fence.group(1).trim();
        }
        return null;
    }

    /** L3：定位首个 {@code &#123;/[} 与末个 {@code &#125;/]} 截取。 */
    private String extractBracketed(String raw) {
        if (raw == null) {
            return null;
        }
        int firstObj = raw.indexOf('{');
        int firstArr = raw.indexOf('[');
        int start = firstNonNegative(firstObj, firstArr);
        int lastObj = raw.lastIndexOf('}');
        int lastArr = raw.lastIndexOf(']');
        int end = Math.max(lastObj, lastArr);
        if (start < 0 || end <= start) {
            return null;
        }
        return raw.substring(start, end + 1).trim();
    }

    private int firstNonNegative(int a, int b) {
        if (a < 0) {
            return b;
        }
        if (b < 0) {
            return a;
        }
        return Math.min(a, b);
    }

    /**
     * L4：字段级正则抽取。针对 {@code target} 的字段/记录组件名，逐字段正则提取并组装为 JSON。
     *
     * @return 组装的 JSON 字符串；一个字段都抽不到时返回 {@code null}
     */
    private String extractByFields(String raw, Class<?> target) {
        if (raw == null || target == null) {
            return null;
        }
        List<String> names = fieldNames(target);
        if (names.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder("{");
        int found = 0;
        for (String name : names) {
            String token = extractFieldToken(raw, name);
            if (token == null) {
                continue;
            }
            if (found++ > 0) {
                sb.append(',');
            }
            sb.append('"').append(name).append("\":").append(token);
        }
        if (found == 0) {
            return null;
        }
        sb.append('}');
        return sb.toString();
    }

    /** 提取单个字段的 JSON 值 token（字符串/数组/对象/数字/布尔/null）。 */
    private String extractFieldToken(String raw, String name) {
        Pattern p = Pattern.compile("\"" + Pattern.quote(name) + "\"\\s*:\\s*("
                + "\"(?:[^\"\\\\]|\\\\.)*\""          // 字符串
                + "|\\[[^\\[\\]]*\\]"                 // 数组
                + "|\\{[^{}]*\\}"                     // 对象
                + "|-?\\d+(?:\\.\\d+)?"               // 数字
                + "|true|false|null)", Pattern.DOTALL);
        Matcher m = p.matcher(raw);
        if (m.find()) {
            return m.group(1);
        }
        return null;
    }

    /** 目标类型的字段名（记录组件优先，其次非静态非合成字段）。 */
    private List<String> fieldNames(Class<?> target) {
        Set<String> names = new LinkedHashSet<>();
        RecordComponent[] components = target.getRecordComponents();
        if (components != null && components.length > 0) {
            for (RecordComponent rc : components) {
                names.add(rc.getName());
            }
        } else {
            for (Field f : target.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && !f.isSynthetic()) {
                    names.add(f.getName());
                }
            }
        }
        return new ArrayList<>(names);
    }

    /** 供调试/日志：解析失败时的错误提示（回喂模型用）。 */
    public String errorHint(String stage, ParsedJson parsed) {
        if (parsed.level() < LEVEL_FIELD_REGEX) {
            return "";
        }
        return "上次输出解析失败（阶段：" + stage + "，命中级别 L" + parsed.level()
                + "），请严格按 Schema 重新输出合法 JSON";
    }
}
