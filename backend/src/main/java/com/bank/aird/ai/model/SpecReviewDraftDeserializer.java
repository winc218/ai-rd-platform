package com.bank.aird.ai.model;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * ③ 需规预评审的容错反序列化：把 SKILL 的对象数组渲染成确定性的一行文字。
 *
 * <p><b>类型为什么保持 {@code List<String>} 不改</b>：③ 的产品口径是「AI 出意见、人最终拍板」，
 * 展示侧本来就是文字列表；改成结构化对象会连带动 Mock 基线、{@code SpecDocService.preReview}
 * 的 VO 形状与前端渲染。代价是丢掉字段级细节（{@code blocking}/{@code category} 等只剩文案），
 * 这是<b>已知限制</b>，记在这里而不是假装没有。</p>
 *
 * <p><b>不做会怎样</b>：SKILL 的 {@code issues} 是对象数组，record 是 {@code List<String>}，
 * Jackson 抛 {@code MismatchedInputException}，{@code bind()} 吞掉返回 null →
 * 整个 ③ 阶段 502。这不是「模型输出不合格」，是我们接不住自己写的契约。</p>
 *
 * <p>渲染格式固定为 {@code [级别][分类] 问题描述 → 建议：…（阻断/非阻断）}，
 * 保证同一条输入每次产出同一行，便于人工比对与回归断言。</p>
 */
public class SpecReviewDraftDeserializer extends JsonDeserializer<SpecReviewDraft> {

    private static final Logger log = LoggerFactory.getLogger(SpecReviewDraftDeserializer.class);

    @Override
    public SpecReviewDraft deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
        JsonNode root = ctxt.readTree(p);
        if (root == null || !root.isObject()) {
            return null;
        }
        return new SpecReviewDraft(
                textOf(root.get("score")),
                decisionOf(root),
                issuesOf(root.get("issues")),
                stringsOf(first(root, "suggestions", "modification_suggestions", "modificationSuggestions")),
                textOf(first(root, "summary", "review_opinion", "reviewOpinion")));
    }

    /** SKILL 只给 {@code decision}，旧 schema 也可能给 {@code conclusion}。 */
    private static String decisionOf(JsonNode root) {
        String d = textOf(first(root, "decision", "conclusion"));
        return d;
    }

    private static List<String> issuesOf(JsonNode v) {
        List<String> out = new ArrayList<>();
        if (v == null || v.isNull()) {
            return out;
        }
        if (v.isTextual()) {
            String s = v.asText().trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
            return out;
        }
        if (!v.isArray()) {
            return out;
        }
        for (JsonNode item : v) {
            String line = renderIssue(item);
            if (line != null) {
                out.add(line);
            }
        }
        return out;
    }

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
        String category = textOf(item.get("category"));
        String evidence = textOf(item.get("evidence"));
        String impact = textOf(item.get("impact"));
        String recommendation = textOf(item.get("recommendation"));
        JsonNode blocking = item.get("blocking");

        StringBuilder sb = new StringBuilder();
        if (severity != null) {
            sb.append('[').append(severity).append(']');
        }
        if (category != null) {
            sb.append('[').append(category).append(']');
        }
        if (sb.length() > 0) {
            sb.append(' ');
        }
        String body = evidence != null ? evidence : impact;
        if (body == null) {
            body = textOf(item.get("id"));
        }
        sb.append(body == null ? "（模型未给出描述）" : body);
        if (recommendation != null && !recommendation.equals(body)) {
            sb.append(" → 建议：").append(recommendation);
        }
        if (blocking != null && blocking.isBoolean()) {
            sb.append(blocking.asBoolean() ? "（阻断）" : "（非阻断）");
        }
        return sb.toString();
    }

    private static List<String> stringsOf(JsonNode v) {
        List<String> out = new ArrayList<>();
        if (v == null || v.isNull()) {
            return out;
        }
        if (v.isTextual()) {
            String s = v.asText().trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
            return out;
        }
        if (!v.isArray()) {
            return out;
        }
        for (JsonNode item : v) {
            String line = renderIssue(item);
            if (line != null) {
                out.add(line);
            }
        }
        return out;
    }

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
}
