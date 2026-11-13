package com.bank.aird.ai;

import com.bank.aird.ai.model.FeatureDraft;
import com.bank.aird.ai.model.StoryDraft;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Skill 输出 → 平台结构 的适配层（v1.2 SKILL 集成）。
 *
 * <p><b>为什么需要它</b>：平台默认 Skill 换成 {@code docs/e2e-trial-20261109/skills}
 * 那批 E2E 适配 Skill 后，④ 特性故事阶段的输出契约变成：</p>
 * <pre>
 * { "summary": "...",
 *   "features":    [ {name, description, priority, sourceRequirement} ],
 *   "userStories": [ {title, description, acceptanceCriteria[], featureRef, priority,
 *                     storyPoint, taskTemplateId, ...} ],
 *   "assumptions": [...], "traceability": [...] }
 * </pre>
 * <p>而平台内部结构是扁平的 {@code FeatureDraft(name, description, stories[])}
 * 与 {@code StoryDraft(title, description, acs[], storyPoint, taskTemplateId, priority)}。
 * 两者字段名与层级都不同，直接反序列化必然 L5 解析失败。</p>
 *
 * <p><b>设计原则</b>：适配只做<b>结构映射与容错</b>，不改写内容；无法映射的字段留空而不是编造。
 * {@code features[].name} 与 {@code userStories[].featureRef} 建立父子关系；
 * 无 {@code features} 但只有 stories 时，包一层同名特征兜底，保证下游能落库。</p>
 */
public final class SkillOutputAdapter {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SkillOutputAdapter() {
    }

    /**
     * 把 Skill 的 {@code {features[], userStories[]}} 结构适配为 {@link FeatureDraft} 列表。
     *
     * @param raw 模型原始输出（可能是 JSON 对象、数组或带围栏的文本）
     * @return 适配后的列表；无法解析时返回 {@code null}（由调用方按 fail-closed 处理）
     */
    public static List<FeatureDraft> toFeatureDrafts(String raw) {
        JsonNode root = readJson(raw);
        if (root == null) {
            return null;
        }
        // 已经是平台扁平数组结构：直接按原结构解析，交给调用方
        if (root.isArray()) {
            return null;
        }
        JsonNode features = root.path("features");
        JsonNode stories = root.path("userStories");
        if (!stories.isArray() && !features.isArray()) {
            return null;
        }

        // 1) 收集 stories，按 featureRef 分组
        Map<String, List<StoryDraft>> byFeature = new LinkedHashMap<>();
        if (stories.isArray()) {
            for (JsonNode s : stories) {
                StoryDraft draft = toStoryDraft(s);
                if (draft == null) {
                    continue;
                }
                String ref = text(s, "featureRef");
                if (ref == null || ref.isBlank()) {
                    ref = "";
                }
                byFeature.computeIfAbsent(ref, k -> new ArrayList<>()).add(draft);
            }
        }

        // 2) 按 features 顺序产出；未被任何 feature 引用的 stories 归入兜底特征
        List<FeatureDraft> result = new ArrayList<>();
        if (features.isArray()) {
            for (JsonNode f : features) {
                String name = text(f, "name");
                if (name == null || name.isBlank()) {
                    continue;
                }
                List<StoryDraft> mine = byFeature.remove(name);
                result.add(new FeatureDraft(name, text(f, "description"),
                        mine == null ? List.of() : mine));
            }
        }

        // 3) 兜底：还有剩余 stories（featureRef 为空或对不上 features.name）
        for (Map.Entry<String, List<StoryDraft>> e : byFeature.entrySet()) {
            if (e.getValue().isEmpty()) {
                continue;
            }
            String name = e.getKey() == null || e.getKey().isBlank()
                    ? "未归类特性" : e.getKey();
            result.add(new FeatureDraft(name, "（模型未提供 features 定义，按 story 的 featureRef 归组）",
                    e.getValue()));
        }
        return result.isEmpty() ? null : result;
    }

    /** 单个 story → {@link StoryDraft}；{@code acceptanceCriteria} 兼容数组与单字符串。 */
    private static StoryDraft toStoryDraft(JsonNode s) {
        if (s == null || !s.isObject()) {
            return null;
        }
        String title = text(s, "title");
        if (title == null || title.isBlank()) {
            return null;
        }
        List<String> acs = new ArrayList<>();
        JsonNode ac = s.path("acceptanceCriteria");
        if (ac.isArray()) {
            for (JsonNode a : ac) {
                if (a.isTextual() && !a.asText().isBlank()) {
                    acs.add(a.asText());
                }
            }
        } else if (ac.isTextual() && !ac.asText().isBlank()) {
            acs.add(ac.asText());
        }
        // storyPoint / taskTemplateId 可能为 null，用 0 表示「未估算」（下游按 0 展示为未评估）
        int storyPoint = s.path("storyPoint").isNumber() ? s.path("storyPoint").asInt() : 0;
        int taskTemplateId = s.path("taskTemplateId").isNumber()
                ? s.path("taskTemplateId").asInt() : 0;
        int priority = s.path("priority").isNumber() ? s.path("priority").asInt() : 2;
        return new StoryDraft(title, text(s, "description"), acs, storyPoint, taskTemplateId, priority);
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isTextual() ? v.asText() : null;
    }

    /** 读 JSON：兼容 ```json 围栏与前后噪声文本。 */
    private static JsonNode readJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim();
        int fence = s.indexOf("```");
        if (fence >= 0) {
            int start = s.indexOf('\n', fence);
            int end = s.lastIndexOf("```");
            if (start > 0 && end > start) {
                s = s.substring(start + 1, end).trim();
            }
        }
        if (!s.startsWith("{") && !s.startsWith("[")) {
            int obj = s.indexOf('{');
            int arr = s.indexOf('[');
            int start = obj >= 0 && (arr < 0 || obj < arr) ? obj : arr;
            if (start < 0) {
                return null;
            }
            int lastObj = s.lastIndexOf('}');
            int lastArr = s.lastIndexOf(']');
            int end = Math.max(lastObj, lastArr);
            if (end <= start) {
                return null;
            }
            s = s.substring(start, end + 1);
        }
        try {
            return MAPPER.readTree(s);
        } catch (Exception e) {
            return null;
        }
    }
}
