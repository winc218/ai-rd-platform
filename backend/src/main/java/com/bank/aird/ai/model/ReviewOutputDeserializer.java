package com.bank.aird.ai.model;

import com.bank.aird.enums.DecisionEnum;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ① 需求可行性评审的容错反序列化：同时吃平台 schema 与 AI 评审 SKILL 的 snake_case 契约。
 *
 * <p><b>为什么不能只靠 {@code @JsonAlias}</b>：SKILL 的 {@code issues} 是<b>一个统一数组</b>，
 * 每项带 {@code severity}（{@code P0}/{@code P1}）；平台 record 要的是拆开的
 * {@code p0Issues} / {@code p1Issues} 两个字符串数组。名字映射表达不了「按 severity 分流」，
 * 这需要逻辑，只能在反序列化器里做。</p>
 *
 * <p><b>为什么必须做（不是可选的兼容性打磨）</b>：不做的话 {@code decision} 恒为 null，
 * 而 {@code p0Open}/{@code p1Open} 恒为 0 —— 页面上就是「78 分 / 决策灰色『-』/ P0 未闭环 0」，
 * 用户读成「78 分零问题」。而 P0 计数正是 {@code requirement.p0Unclosed} 的数据源。
 * 也就是说：缺这一层，AI 给出的问题清单会被系统性地抹平。</p>
 *
 * <p><b>字段取值规则</b>：</p>
 * <ul>
 *   <li>每个字段先按平台名（{@code p0Open}）找，找不到再按 SKILL 名（{@code p0_open_count}）找。</li>
 *   <li>{@code decision}：先取 {@code decision}/{@code conclusion}；若同时给了 {@code score}，
 *       按「取更严格的一方」合并（READY &lt; CONDITIONAL &lt; NOT_READY）。
 *       理由双向：既不让模型的谨慎被一个汇总分掩盖，也不让模型的乐观压过低分。</li>
 *   <li>{@code p0Open > 0} 时<b>封顶 CONDITIONAL</b>（SKILL 原话：存在未闭环 P0 时不得评
 *       {@code develop_ready}），并 {@code WARN} 打出原值——不能静默改判。</li>
 *   <li>没有给 {@code p0Issues}/{@code p1Issues} 但有统一 {@code issues} 时，按 {@code severity}
 *       分流；项内取 {@code evidence}/{@code impact}/{@code recommendation} 拼成一行可读描述
 *       （平台列本身是字符串列表，存结构化对象会连带动前端与 Mock 基线）。</li>
 *   <li>无法识别的 {@code decision} 词表：返回 {@code null} 并 {@code WARN}，由
 *       {@code RealAiGateway.requireParsedRecorded} 判失败（502 + 留痕），<b>绝不默认通过</b>。</li>
 * </ul>
 */
public class ReviewOutputDeserializer extends JsonDeserializer<ReviewOutput> {

    private static final Logger log = LoggerFactory.getLogger(ReviewOutputDeserializer.class);

    @Override
    public ReviewOutput deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
        JsonNode root = ctxt.readTree(p);
        if (root == null || !root.isObject()) {
            return null;
        }

        BigDecimal score = decimalOf(first(root, "score"));
        List<Map<String, Object>> dimensions = mapsOf(first(root, "dimensions"));

        // issues：平台可能直接给两个数组，也可能给 SKILL 的统一数组
        List<String> p0Issues = stringsOf(first(root, "p0Issues", "p0_issues"));
        List<String> p1Issues = stringsOf(first(root, "p1Issues", "p1_issues"));
        JsonNode unifiedIssues = first(root, "issues");
        if (p0Issues.isEmpty() && p1Issues.isEmpty() && unifiedIssues != null && unifiedIssues.isArray()) {
            for (JsonNode item : unifiedIssues) {
                String line = renderIssue(item);
                if (line == null) {
                    continue;
                }
                if ("P0".equalsIgnoreCase(textOf(item.get("severity")))) {
                    p0Issues.add(line);
                } else if ("P1".equalsIgnoreCase(textOf(item.get("severity")))) {
                    p1Issues.add(line);
                } else {
                    // 级别不明的问题不能丢：归入 P1 会掩盖严重性，归 P0 会夸大严重性，
                    // 因此保留在 P1 描述里但在文案上标注级别缺失，交由人工判级。
                    log.warn("① 评审 issues 存在无法识别 severity 的条目，归入 P1 并标注：{}",
                            textOf(item.get("id")));
                    p1Issues.add("[级别缺失] " + line);
                }
            }
        }

        // 计数：优先用模型给的，缺失时按分流结果兜底（否则 p0Open=0 会读成「没有 P0」）
        int p0Open = intOf(first(root, "p0Open", "p0_open_count"), p0Issues.size());
        int p1Open = intOf(first(root, "p1Open", "p1_open_count"), p1Issues.size());

        String rawDecision = textOf(first(root, "decision", "conclusion"));
        DecisionEnum decision = DecisionEnum.fromJson(rawDecision);
        if (rawDecision != null && decision == null) {
            log.warn("① 评审结论词表无法识别：{}（已按缺失处理，将由上游判失败）", rawDecision);
        }

        // 结论与分数不一致 → 取更严格的一方
        if (decision != null && score != null) {
            DecisionEnum byScore = DecisionEnum.fromScore(score);
            DecisionEnum merged = DecisionEnum.stricter(decision, byScore);
            if (merged != decision) {
                log.warn("① 评审结论与分数不一致：conclusion={}（{}）score={}（{}），取更严格的 {}",
                        rawDecision, decision, score, byScore, merged);
            }
            decision = merged;
        }

        // 存在未闭环 P0 时封顶 CONDITIONAL（SKILL 明文约束）
        if (decision == DecisionEnum.READY && p0Open > 0) {
            log.warn("① 存在 {} 个未闭环 P0，结论由 READY 封顶为 CONDITIONAL（SKILL 约束）", p0Open);
            decision = DecisionEnum.CONDITIONAL;
        }

        return new ReviewOutput(score, decision, p0Open, p1Open, dimensions, p0Issues, p1Issues,
                textOf(first(root, "reviewOpinion", "review_opinion")),
                stringsOf(first(root, "modificationSuggestions", "modification_suggestions")),
                stringsOf(first(root, "clarificationQuestions", "clarification_questions")));
    }

    /** 把一条 issue 对象渲染成一行；纯字符串条目原样返回。 */
    private static String renderIssue(JsonNode item) {
        if (item == null || item.isNull()) {
            return null;
        }
        if (item.isTextual()) {
            String s = item.asText().trim();
            return s.isEmpty() ? null : s;
        }
        if (!item.isObject()) {
            return null;
        }
        String severity = textOf(item.get("severity"));
        String dimension = textOf(item.get("dimension"));
        String evidence = textOf(item.get("evidence"));
        String impact = textOf(item.get("impact"));
        String recommendation = textOf(item.get("recommendation"));

        StringBuilder sb = new StringBuilder();
        if (severity != null) {
            sb.append('[').append(severity).append(']');
        }
        if (dimension != null) {
            sb.append('[').append(dimension).append(']');
        }
        if (sb.length() > 0) {
            sb.append(' ');
        }
        // 优先用问题本身（evidence），没有就用 impact 兜底
        String body = evidence != null ? evidence : impact;
        if (body == null) {
            body = textOf(item.get("id"));
        }
        sb.append(body == null ? "（模型未给出描述）" : body);
        if (!body.equals(recommendation) && recommendation != null) {
            sb.append(" → 建议：").append(recommendation);
        }
        return sb.toString();
    }

    // ---------- 取值小工具：平台名优先，SKILL 名兜底 ----------

    private static JsonNode first(JsonNode root, String... names) {
        for (String n : names) {
            JsonNode v = root.get(n);
            if (v != null && !v.isNull()) {
                return v;
            }
        }
        return null;
    }

    private static String textOf(JsonNode v) {
        if (v == null || v.isNull()) {
            return null;
        }
        String s = v.isTextual() ? v.asText() : v.toString();
        s = s == null ? null : s.trim();
        return s == null || s.isEmpty() ? null : s;
    }

    private static BigDecimal decimalOf(JsonNode v) {
        if (v == null || v.isNull()) {
            return null;
        }
        if (v.isNumber()) {
            return v.decimalValue();
        }
        String s = textOf(v);
        if (s == null) {
            return null;
        }
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException e) {
            log.warn("① 评审 score 无法解析为数字：{}", s);
            return null;
        }
    }

    private static int intOf(JsonNode v, int fallback) {
        if (v == null || v.isNull()) {
            return fallback;
        }
        if (v.isNumber()) {
            return v.asInt();
        }
        String s = textOf(v);
        if (s == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> stringsOf(JsonNode v) {
        if (v == null || v.isNull()) {
            return new ArrayList<>();
        }
        if (v.isTextual()) {
            String s = v.asText().trim();
            return s.isEmpty() ? new ArrayList<>() : new ArrayList<>(List.of(s));
        }
        if (!v.isArray()) {
            return new ArrayList<>();
        }
        List<String> out = new ArrayList<>();
        for (JsonNode item : v) {
            String line = renderIssue(item);
            if (line != null) {
                out.add(line);
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> mapsOf(JsonNode v) {
        if (v == null || !v.isArray()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode item : v) {
            if (!item.isObject()) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            item.fields().forEachRemaining(e -> {
                JsonNode val = e.getValue();
                if (val.isTextual()) {
                    m.put(e.getKey(), val.asText());
                } else if (val.isNumber()) {
                    m.put(e.getKey(), val.numberValue());
                } else if (val.isBoolean()) {
                    m.put(e.getKey(), val.asBoolean());
                } else {
                    m.put(e.getKey(), val.toString());
                }
            });
            out.add(m);
        }
        return out;
    }
}
