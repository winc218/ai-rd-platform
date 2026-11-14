package com.bank.aird.ai;

import com.bank.aird.ai.model.FeatureDraft;
import com.bank.aird.ai.model.StoryDraft;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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

    private static final Logger log = LoggerFactory.getLogger(SkillOutputAdapter.class);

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

    /**
     * 把 ⑤⑥⑦ 生成类 SKILL 输出适配为平台的文件级结果（{@code List<Map<String,Object>>}）。
     *
     * <p><b>为什么需要它（卡点 B / 第六个坑）</b>：SKILL
     * {@code e2e_code_generate/SKILL.md:63} 要求文件项是
     * {@code fileName/changeType/content/storyRefs/taskRefs}，平台内置 Schema
     * （{@link AiOutputSchemas#fileResultsSchema()}）原来要求 {@code path/content/language}。
     * 两套字段名在同一条 prompt 里并存，模型给哪个都算合规；而下游
     * {@code ArtifactResultService.upsertAll} 只认 {@code fileName}，且
     * {@code artifact_result.file_name} 是 {@code NOT NULL}，缺了就<b>直接撞约束炸 500</b>。</p>
     *
     * <p><b>归一化顺序</b>：{@code fileName} → {@code path} → {@code unknown-<index>}。
     * 只做结构映射与兜底，不改写 {@code content}，也<b>不编造 {@code passed}</b>
     * ——生成侧是否通过由评审侧决定。</p>
     *
     * @param raw 模型原始输出（JSON 对象、纯 files 数组、或带围栏的文本）
     * @return 归一化后的文件项；无法解析或缺 {@code files} 数组时返回 {@code null}
     *         （由调用方 fail-closed，不得当成功）
     */
    public static List<Map<String, Object>> toFileResults(String raw) {
        JsonNode root = readJson(raw);
        if (root == null) {
            return null;
        }
        JsonNode files = root.isArray() ? root : root.path("files");
        if (!files.isArray()) {
            return null;
        }
        List<Map<String, Object>> out = new ArrayList<>();
        int index = 0;
        for (JsonNode f : files) {
            if (!f.isObject()) {
                continue;
            }
            Map<String, Object> entry = toFileEntry(f);
            entry.put("fileName", resolveFileName(entry, index));
            out.add(entry);
            index++;
        }
        return out;
    }

    /**
     * 对已有的文件级结果补 {@code fileName}（幂等，可在 {@code upsertAll} 之前调用）。
     *
     * <p>供 {@code RealAiGateway.fileResults} 在解析链之后统一过一道：
     * 模型可能按 SKILL 给 {@code fileName}，也可能按旧 Schema 只给 {@code path}。</p>
     *
     * @param files 原文件级结果（可为 null / 含 null 元素）
     * @return 新列表（不修改入参）；null 元素被丢弃
     */
    public static List<Map<String, Object>> normalizeFileNames(List<Map<String, Object>> files) {
        if (files == null) {
            return null;
        }
        List<Map<String, Object>> out = new ArrayList<>(files.size());
        int index = 0;
        for (Map<String, Object> f : files) {
            if (f == null) {
                continue;
            }
            Map<String, Object> copy = new LinkedHashMap<>(f);
            copy.put("fileName", resolveFileName(copy, index));
            out.add(copy);
            index++;
        }
        return out;
    }

    /** {@code fileName} → {@code path} → {@code unknown-<index>}；绝不返回 null/空白。 */
    private static String resolveFileName(Map<String, Object> entry, int index) {
        String name = textOf(entry.get("fileName"));
        if (name != null) {
            return name;
        }
        String path = textOf(entry.get("path"));
        if (path != null) {
            return path;
        }
        return "unknown-" + index;
    }

    private static String textOf(Object v) {
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> toFileEntry(JsonNode f) {
        // 原样保留模型给的字段（storyRefs/taskRefs/changeType 等），只补 fileName
        Map<String, Object> entry = MAPPER.convertValue(f, Map.class);
        return entry == null ? new LinkedHashMap<>() : new LinkedHashMap<>(entry);
    }

    /**
     * 把 ⑥⑧⑩ 评审类 SKILL 输出适配为平台评审结论。
     *
     * <p><b>为什么必须单独适配（卡点 C，最危险的一处）</b>：SKILL
     * {@code e2e_code_review/SKILL.md:55-64} 输出 {@code overallPassed}（顶层布尔）+
     * {@code issues}（对象数组），平台原来要求 {@code passed} + 字符串数组。
     * {@code RealAiGateway.fileResults} 用 {@code Map.class} 解析，<b>永不报错</b>，
     * 于是 {@code verdict.get("passed")} 恒为 {@code null} → {@code reviewPassed} 恒 false，
     * 而且<b>不留任何错误痕迹</b>：既不报错、也永远不通过。</p>
     *
     * <p><b>取值优先级</b>：{@code overallPassed} → {@code passed}（{@code overallPassed} 优先，
     * 因为 SKILL.md 是外部契约，可能被独立更新）。两者都没有时返回 {@code null}，
     * 由调用方 fail-closed——<b>绝不默认当通过</b>。</p>
     *
     * @param raw 模型原始评审输出
     * @return 归一化后的结论（含 {@code passed}，保留 {@code issues}/{@code summary} 等原字段）；
     *         无结论字段或无法解析时返回 {@code null}
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> toReviewVerdict(String raw) {
        JsonNode root = readJson(raw);
        if (root == null || !root.isObject()) {
            return null;
        }
        return toReviewVerdict(MAPPER.convertValue(root, Map.class));
    }

    /**
     * 同上，但输入是<b>解析链已经产出的结构</b>（{@code AiStructuredOutputService.parseStage} 的 value）。
     *
     * <p><b>为什么调用方要用这个重载而不是重新解析原文</b>：解析链有 L1–L4 修复级别，
     * 模型输出可能靠修复才解析成功（去尾逗号、补引号等）。若拿原始文本再走一遍严格 JSON 解析，
     * 会把「本来已经解析成功」的评审结论判成不可解析 → fail-closed 误杀，这是比原缺陷更坏的回归。
     * 所以网关一律从 {@code parsed.value()} 取结论，原文只在没有结构化结果时才用。</p>
     */
    public static Map<String, Object> toReviewVerdict(Map<String, Object> parsed) {
        if (parsed == null) {
            return null;
        }
        Boolean passed = boolOfValue(parsed.get("overallPassed"));
        if (passed == null) {
            passed = boolOfValue(parsed.get("passed"));
        }
        if (passed == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>(parsed);
        out.put("passed", passed);
        return out;
    }

    /** 布尔三态（对 Object 版本）：true/false 有效；缺失、null、其它类型一律 null。 */
    private static Boolean boolOfValue(Object v) {
        if (v instanceof Boolean b) {
            return b;
        }
        if (v instanceof String s) {
            String t = s.trim().toLowerCase(java.util.Locale.ROOT);
            if ("true".equals(t)) {
                return Boolean.TRUE;
            }
            if ("false".equals(t)) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    /**
     * 把评审的<b>逐文件</b>结论按 {@code fileName} 合并进生成侧文件列表（卡点 B）。
     *
     * <p><b>为什么需要这一步</b>：{@code AutoLoopOrchestrator} 的放行判据是
     * {@code !Boolean.TRUE.equals(fr.get("passed"))} → 未达标，而它读的 files 来自<b>生成侧</b>响应。
     * {@code e2e_code_generate/SKILL.md} 的 {@code files[]} 只有
     * {@code fileName/changeType/content/storyRefs/taskRefs}，<b>没有 passed</b>；
     * 评审结论落在 verdict 的 {@code files[]} 里，两者此前没有任何合并点。
     * 结果是真实模式下 {@code passed} 恒 null → 每轮都判「未达标」→ 重试到上限阻断，
     * 用户在页面上看到的是「代码质量不过」，实际是字段没合上——正是共识三要防的假信号。</p>
     *
     * <p><b>合并规则</b>：</p>
     * <ol>
     *   <li>按 {@code fileName} 精确匹配（两侧都已过 {@link #normalizeFileNames}，名字可直接比），
     *       命中则并入 {@code passed} / {@code score} / {@code detailText} / {@code issues}
     *       ——后三个正是 {@code ArtifactResultService.upsertAll} 落库要读的字段，
     *       不并入的话 artifact 行会是空的，⑤ 详情页与 ⑧ 聚合都看不到内容。</li>
     *   <li>评审侧<b>没有提及</b>的生成侧文件：<b>保持 {@code passed} 缺失</b>，
     *       既<b>不补 true</b>（那是假通过），也<b>不补 false</b>（那是假不通过），
     *       让上游继续 fail-closed 阻断，同时 {@code WARN} 一条——「模型漏评了这个文件」
     *       是必须让人看见的事实，不能静默。</li>
     *   <li>评审侧有、生成侧没有的 {@code fileName}：只 {@code WARN}，不塞进结果。</li>
     *   <li>verdict 没有逐文件 {@code files[]}（只有顶层 {@code overallPassed}）时，
     *       <b>不</b>把顶层结论摊到每个文件上——那会把「整体通过」放大成「每个文件都通过」，
     *       属于造数据。此时原样返回。</li>
     * </ol>
     *
     * @param genFiles 生成侧文件级结果（可为 null / 含 null 元素）
     * @param verdict  评审结论（{@link #toReviewVerdict} 的产物，可为 null）
     * @return 合并后的新列表（不修改入参）；{@code genFiles} 为 null 时返回 null
     */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> mergeFileVerdicts(List<Map<String, Object>> genFiles,
                                                              Map<String, Object> verdict) {
        if (genFiles == null) {
            return null;
        }
        Map<String, Map<String, Object>> reviewed = new LinkedHashMap<>();
        Object rawFiles = verdict == null ? null : verdict.get("files");
        if (rawFiles instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m)) {
                    continue;
                }
                Map<String, Object> entry = (Map<String, Object>) m;
                // 只按模型真给出的名字建索引（fileName 或 path）。不参与 unknown-<i> 兜底：
                // 双方都没有名字时按序号硬配，等于用位置猜对应关系，猜错了就是给错文件发通过。
                String name = explicitNameOf(entry);
                if (name != null && !reviewed.containsKey(name)) {
                    reviewed.put(name, entry);
                }
            }
        }

        List<Map<String, Object>> out = new ArrayList<>(genFiles.size());
        int index = 0;
        for (Map<String, Object> f : genFiles) {
            if (f == null) {
                continue;
            }
            Map<String, Object> merged = new LinkedHashMap<>(f);
            // 自己兜底，不假设调用方已经过 normalizeFileNames：
            // 生产路径里 parseFiles 会先归一化，但单独调用本方法（或将来换了调用点）时
            // 生成侧可能只有 path，那时若只读 fileName 就会静默匹配不上。
            String name = explicitNameOf(merged);
            Map<String, Object> review = name == null ? null : reviewed.get(name);
            if (review == null) {
                // 保留 passed 缺失状态：上游继续 fail-closed，不替模型做决定
                log.warn("评审未涉及文件 {}，保持 passed 缺失（该文件不会被判为通过）", name);
                out.add(merged);
                index++;
                continue;
            }
            reviewed.remove(name);
            Boolean passed = boolOfValue(review.get("passed"));
            if (passed == null) {
                log.warn("评审里文件 {} 没有可判读的 passed，保持缺失（按未通过处理）", name);
            } else {
                merged.put("passed", passed);
            }
            copyIfPresent(review, merged, "score");
            copyIfPresent(review, merged, "detailText");
            copyIfPresent(review, merged, "issues");
            out.add(merged);
            index++;
        }
        for (String leftover : reviewed.keySet()) {
            log.warn("评审给出了生成结果里不存在的文件 {}，已忽略", leftover);
        }
        return out;
    }

    /** 只看模型真给出的名字：{@code fileName} 优先生效，其次 {@code path}；都没有返回 null。 */
    private static String explicitNameOf(Map<String, Object> entry) {
        String name = textOf(entry.get("fileName"));
        return name != null ? name : textOf(entry.get("path"));
    }

    private static void copyIfPresent(Map<String, Object> from, Map<String, Object> to, String key) {
        Object v = from.get(key);
        if (v != null) {
            to.put(key, v);
        }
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
