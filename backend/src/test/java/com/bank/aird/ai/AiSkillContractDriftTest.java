package com.bank.aird.ai;

import com.bank.aird.ai.model.FeatureDraft;
import com.bank.aird.ai.model.ReviewOutput;
import com.bank.aird.ai.model.SpecReviewDraft;
import com.bank.aird.enums.SkillStageEnum;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 三侧契约对齐的<b>表驱动</b>护栏：SKILL.md ↔ 内置 Schema ↔ 绑定侧。
 *
 * <p><b>为什么需要它</b>：v1.2 这一轮连续踩了同一个坑——AI 输出契约的<b>三份声明各写各的</b>：</p>
 * <ol>
 *   <li>输入侧 {@code docs/e2e-trial-20261109/skills/<stage>/SKILL.md} 的「输出约束」；</li>
 *   <li>输出侧 {@link AiOutputSchemas#of}（它被打进 system prompt，等于<b>给模型看的指令</b>）；</li>
 *   <li>绑定侧 {@code ai/model} 的 record 组件 + 自定义反序列化器认的别名。</li>
 * </ol>
 * <p>卡点 A（schema 要 {@code path}、SKILL 要 {@code fileName}）、卡点 C（schema 要 {@code passed}、
 * SKILL 要 {@code overallPassed}），以及 ①③ 的 {@code conclusion}/{@code issues} 漏接，都是这三份里
 * 任意两份对不上，而<b>第三份不会报错</b>——它只是静默地少绑一个字段，或者干脆退到 L4「绑定成功但对象残缺」。
 * 整轮整轮的返工都花在人肉发现这类漂移上。</p>
 *
 * <p><b>它断言什么（每阶段两条，与 Chief 定的口径一致）</b>：</p>
 * <ol>
 *   <li>schema 声明的每个字段，绑定侧都认得出——否则模型<b>照我们自己的 schema 输出反而绑不上</b>；</li>
 *   <li>SKILL 声明的每个字段，绑定侧都认得出——否则 SKILL 一改名就退 L4。</li>
 * </ol>
 *
 * <p><b>「认得出」怎么算</b>：不比对名字，而是<b>真的绑一次</b>。为每个字段准备一份样例值，
 * 放进它该在的位置，走真实绑定路径（①③ 走 record 的自定义反序列化器；④ 的两条路各走一遍：
 * SKILL 形状走 {@link SkillOutputAdapter#toFeatureDrafts}，schema 形状走 {@code FeatureDraft[]}），
 * 再看结果与「不放这个字段」的基线<b>是否有差异</b>。有差异 = 值真的落到了某个组件上。
 * 用容错 mapper 是有意的：未知字段被忽略 → 与基线相同 → 判为「认不出」，这正是要的结论；
 * 换成严格 mapper 会抛异常，反而把「不认」误判成「有问题所以算特殊」。</p>
 *
 * <p><b>「认不出」不等于失败</b>：{@link ReviewOutput} 的组件名被 Mock 基线钉死
 * （见该类注释），SKILL 里有几个字段平台确实没有对应组件，例如 ① 的 {@code assumptions}。
 * 这些进各阶段的 {@code DROPPED} 表，并断言「放了它，结果与基线<b>逐字相同</b>」——
 * 即<b>被容忍、不炸、也不留痕</b>。这条断言还有个副作用：哪天有人真把它接上了，
 * 测试立刻红并提示把表项删掉，所以表不会腐烂。</p>
 *
 * <p><b>漂移怎么变红</b>：字段集是<b>运行时从 SKILL.md 和 schema 现读的</b>，不是写死在测试里。
 * 所以 SKILL 改一个字段名、schema 多加一个键，都会让某个字段既不在样例表、也不在 DROPPED 表，
 * 测试直接报「未分类字段 X，需要人工裁决」。这个测试存在的唯一目的就是：
 * <b>让下一个人必须做一次决定，而不是又一次静默丢字段</b>。</p>
 *
 * <p><b>读不到 SKILL.md 就 skip</b>：文件不存在时 {@code skip} 并打印试过的路径，不 fail——
 * 否则换台机器或换个检出目录就会全红，那是噪音不是信号。</p>
 *
 * <p><b>范围</b>：本轮只做 ①③④（{@code REQUIREMENT_REVIEW} / {@code SPEC_REVIEW} /
 * {@code FEATURE_STORY_GENERATE}）。⑤–⑩ 等后续批次，按同样的表结构追加即可。</p>
 */
class AiSkillContractDriftTest {

    /** 容错 mapper：未知字段被忽略，从而与基线相同（= 认不出），见类注释。 */
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static final String SECTION = "## 输出约束";

    // ================================================================= ① ①

    @Test
    @DisplayName("① 需求评审：schema / SKILL / 绑定侧三侧无漂移")
    void requirementReviewContractHasNoDrift() {
        Path md = skillMd("e2e_requirement_review");
        assumeTrue(md != null, "找不到 e2e_requirement_review/SKILL.md，跳过。试过："
                + skillMdCandidates("e2e_requirement_review"));

        Set<String> fromSchema = schemaFieldNames(SkillStageEnum.REQUIREMENT_REVIEW);
        Set<String> fromSkill = skillFieldNames(md);
        assertTrue(fromSchema.containsAll(List.of("score", "decision", "p0Open", "p0Issues")),
                "schema 字段集解析异常，实际=" + fromSchema);
        assertTrue(fromSkill.containsAll(List.of("score", "conclusion", "issues")),
                "SKILL 字段集解析异常，实际=" + fromSkill);

        assertNoDrift("①", fromSchema, fromSkill,
                AiSkillContractDriftTest::probeReview,
                Map.ofEntries(
                        Map.entry("assumptions",
                                "SKILL 要求输出显式假设，但 ReviewOutput 无对应组件；容忍不报错，数据不入库"),
                        Map.entry("alternatives",
                                "SKILL 要求输出备选方案，但 ReviewOutput 无对应组件；容忍不报错，数据不入库")));
    }

    // ================================================================= ③ ③

    @Test
    @DisplayName("③ 需规预评审：schema / SKILL / 绑定侧三侧无漂移")
    void specReviewContractHasNoDrift() {
        Path md = skillMd("e2e_spec_review");
        assumeTrue(md != null, "找不到 e2e_spec_review/SKILL.md，跳过。试过："
                + skillMdCandidates("e2e_spec_review"));

        Set<String> fromSchema = schemaFieldNames(SkillStageEnum.SPEC_REVIEW);
        Set<String> fromSkill = skillFieldNames(md);
        assertTrue(fromSkill.containsAll(List.of("decision", "issues", "summary")),
                "SKILL 字段集解析异常，实际=" + fromSkill);

        assertNoDrift("③", fromSchema, fromSkill,
                AiSkillContractDriftTest::probeSpecReview,
                Map.ofEntries(
                        Map.entry("reviewedArtifact",
                                "SKILL 要求回显被评审物件版本，但 SpecReviewDraft 无对应组件"),
                        Map.entry("requirementCoverage",
                                "SKILL 要求输出上游覆盖计数，但 SpecReviewDraft 无对应组件"),
                        Map.entry("traceabilityGaps",
                                "SKILL 要求输出追溯缺口，但 SpecReviewDraft 无对应组件"),
                        Map.entry("nfrGaps",
                                "SKILL 要求输出 NFR 缺口，但 SpecReviewDraft 无对应组件"),
                        Map.entry("clarificationQuestions",
                                "SKILL 要求输出待澄清问题，但 SpecReviewDraft 无对应组件"
                                        + "（① 有同名组件，故 ③ 这条容易被误以为已接）"),
                        Map.entry("previousCommentsResolution",
                                "SKILL 要求输出打回意见闭环情况，但 SpecReviewDraft 无对应组件")));
    }

    // ================================================================= ④ ④

    @Test
    @DisplayName("④ 特性故事：schema / SKILL / 绑定侧三侧无漂移")
    void featureStoryContractHasNoDrift() {
        Path md = skillMd("e2e_feature_story_generate");
        assumeTrue(md != null, "找不到 e2e_feature_story_generate/SKILL.md，跳过。试过："
                + skillMdCandidates("e2e_feature_story_generate"));

        Set<String> fromSchema = schemaFieldNames(SkillStageEnum.FEATURE_STORY_GENERATE);
        Set<String> fromSkill = skillFieldNames(md);
        assertTrue(fromSchema.containsAll(List.of("name", "description", "stories", "acs")),
                "schema 字段集解析异常，实际=" + fromSchema);
        assertTrue(fromSkill.containsAll(List.of("features", "userStories", "acceptanceCriteria")),
                "SKILL 字段集解析异常，实际=" + fromSkill);

        assertNoDrift("④", fromSchema, fromSkill,
                AiSkillContractDriftTest::probeFeatureStory,
                Map.ofEntries(
                        Map.entry("summary",
                                "SkillOutputAdapter 只取 features/userStories，综述不参与结构映射"),
                        Map.entry("traceability",
                                "SKILL 要求输出追溯矩阵，但 FeatureDraft/StoryDraft 无对应组件"),
                        Map.entry("assumptions",
                                "SKILL 要求输出显式假设，但 FeatureDraft/StoryDraft 无对应组件"),
                        Map.entry("categoryEpic",
                                "SKILL 要求 story 带分组字段，但 StoryDraft 无对应组件"),
                        Map.entry("requirement",
                                "SKILL 要求 story 带原需求引用，但 StoryDraft 无对应组件"),
                        Map.entry("painPoint",
                                "SKILL 要求 story 带痛点，但 StoryDraft 无对应组件"),
                        Map.entry("createdDate",
                                "SKILL 要求 story 带创建日期，但 StoryDraft 无对应组件"),
                        Map.entry("investCheck",
                                "SKILL 要求输出 INVEST 自检六项布尔值，但 StoryDraft 无对应组件")));
    }

    // ================================================================= 断言核心

    /**
     * 两个来源声明的字段，绑定侧都要认得出；认不出的必须逐个登记理由。
     *
     * @param label     阶段名（只用于报错文案）
     * @param schema    输出侧 {@link AiOutputSchemas} 声明的字段集
     * @param skill     输入侧 SKILL.md 声明的字段集
     * @param probe     绑定探针：给字段名返回绑定结果；给 {@code null} 返回基线
     * @param dropped   本阶段「声明了但故意不接」的字段 → 原因
     */
    private static void assertNoDrift(String label, Set<String> schema, Set<String> skill,
                                      Function<String, String> probe, Map<String, String> dropped) {
        String baseline = probe.apply(null);
        assertNotNull(baseline, label + " 绑定基线为 null，探针本身有问题");

        // 方向一：schema 声明的字段，绑定侧必须认得出。
        // schema 是给模型看的指令，我们自己下发的字段却绑不上，就是「照自己的 schema 输出反而失败」。
        for (String f : new TreeSet<>(schema)) {
            assertFalse(dropped.containsKey(f),
                    label + " 字段 `" + f + "` 被登记为「故意不接」，但它同时是 schema 自己下发的字段，"
                            + "两者矛盾：要么从 schema 里删掉，要么在绑定侧接上");
            assertNotSameAsBaseline(label, "schema", f, schema, probe, baseline,
                    "（模型照 schema 输出会丢这个字段）");
        }

        // 方向二：SKILL 声明的字段，绑定侧必须认得出，或明确登记为「故意不接」。
        for (String f : new TreeSet<>(skill)) {
            String reason = dropped.get(f);
            if (reason != null) {
                // 登记了就必须真的「容忍但不留痕」：绑定结果与基线逐字相同。
                assertEquals(baseline, probe.apply(f),
                        label + " 字段 `" + f + "` 登记在 DROPPED（理由：" + reason + "），"
                                + "但绑定侧实际上已经认它了；请删掉该条并按普通字段验证");
                continue;
            }
            assertNotSameAsBaseline(label, "SKILL", f, skill, probe, baseline,
                    "（真实模式下该字段会静默丢失，或整条退到 L4）");
        }

        // 表不得腐烂：本阶段已经不再声明的字段必须从 DROPPED 里删掉，否则它会一直静默生效。
        Set<String> union = new LinkedHashSet<>(schema);
        union.addAll(skill);
        for (String f : dropped.keySet()) {
            assertTrue(union.contains(f),
                    label + " 的 DROPPED 表里 `" + f + "` 已不被任何一侧声明，请删除该条");
        }
    }

    /** 放了这个字段的结果必须与基线不同，否则说明绑定侧把它吃掉了。 */
    private static void assertNotSameAsBaseline(String label, String source, String field,
                                                Set<String> declared,
                                                Function<String, String> probe, String baseline,
                                                String consequence) {
        assertTrue(SAMPLES.containsKey(field),
                label + " 出现未分类字段 `" + field + "`，需要人工裁决：\n"
                        + "  · 能接上 → 在样例表里补样例值，让绑定侧真的认它；\n"
                        + "  · 接不上（且来自 SKILL）→ 加进该阶段的 DROPPED 表并写清原因，"
                        + "测试会额外断言它「容忍但不留痕」；\n"
                        + "  · 接不上（且来自 schema）→ schema 下发了自己绑不上的字段，必须先改 schema 或补绑定。\n"
                        + "  来源=" + source + "  阶段=" + label + "  该侧全部字段=" + new TreeSet<>(declared));
        assertEquals(true, !baseline.equals(probe.apply(field)),
                label + " " + source + " 声明了 `" + field + "`，但我方绑定侧读不出来" + consequence
                        + "。该侧全部字段=" + new TreeSet<>(declared));
    }

    // ================================================================= 样例值

    /**
     * 字段名 → JSON 片段。同名在不同阶段语义不同（如 ③/④ 的 {@code summary}），
     * 但样例值只用于「放进去后结果有没有变化」，语义差异不影响判定。
     */
    private static final Map<String, String> SAMPLES = new LinkedHashMap<>();

    static {
        // ① 需求评审（schema 名 + SKILL 名）
        SAMPLES.put("score", "77");
        SAMPLES.put("decision", "\"READY\"");
        SAMPLES.put("conclusion", "\"develop_ready\"");
        SAMPLES.put("p0Open", "2");
        SAMPLES.put("p0_open_count", "2");
        SAMPLES.put("p1Open", "1");
        SAMPLES.put("p1_open_count", "1");
        SAMPLES.put("dimensions", "[{\"name\":\"业务完整性\",\"score\":80,\"comment\":\"ok\"}]");
        SAMPLES.put("p0Issues", "[\"[P0] 缺失败分支\"]");
        SAMPLES.put("p1Issues", "[\"[P1] 缺量化指标\"]");
        SAMPLES.put("issues",
                "[{\"id\":\"I1\",\"severity\":\"P0\",\"dimension\":\"业务完整性\","
                        + "\"evidence\":\"缺失败分支\",\"impact\":\"风险\","
                        + "\"recommendation\":\"补失败流程\",\"status\":\"OPEN\"}]");
        SAMPLES.put("reviewOpinion", "\"意见-探针\"");
        SAMPLES.put("review_opinion", "\"意见-探针\"");
        SAMPLES.put("modificationSuggestions", "[\"建议-探针\"]");
        SAMPLES.put("modification_suggestions", "[\"建议-探针\"]");
        SAMPLES.put("clarificationQuestions", "[\"问题-探针\"]");
        SAMPLES.put("clarification_questions", "[\"问题-探针\"]");
        SAMPLES.put("assumptions", "[\"假设-探针\"]");
        SAMPLES.put("alternatives",
                "[{\"topic\":\"取舍\",\"options\":[\"A\",\"B\"],\"tradeoffs\":\"x\","
                        + "\"recommendation\":\"A\"}]");

        // ③ 需规预评审（schema 名 + SKILL 名）
        SAMPLES.put("suggestions", "[\"建议-探针\"]");
        SAMPLES.put("summary", "\"总结-探针\"");
        SAMPLES.put("reviewedArtifact",
                "{\"requirementId\":\"R1\",\"title\":\"t\",\"version\":\"1\"}");
        SAMPLES.put("requirementCoverage",
                "{\"upstreamTotal\":3,\"fullyCovered\":3}");
        SAMPLES.put("traceabilityGaps", "[\"缺口\"]");
        SAMPLES.put("nfrGaps", "[\"NFR 缺口\"]");
        SAMPLES.put("previousCommentsResolution",
                "[{\"comment\":\"c\",\"status\":\"RESOLVED\",\"evidence\":\"e\"}]");

        // ④ 特性故事（schema 名 + SKILL 名）
        SAMPLES.put("name", "\"PROBE-F\"");
        SAMPLES.put("description", "\"PROBE-D\"");
        SAMPLES.put("stories",
                "[{\"title\":\"T2\",\"description\":\"s2\",\"acs\":[],"
                        + "\"storyPoint\":0,\"taskTemplateId\":0,\"priority\":2}]");
        SAMPLES.put("title", "\"PROBE-T\"");
        SAMPLES.put("acs", "[\"Given A, When B, Then C\"]");
        SAMPLES.put("acceptanceCriteria", "[\"Given A, When B, Then C\"]");
        SAMPLES.put("storyPoint", "7");
        SAMPLES.put("taskTemplateId", "11");
        SAMPLES.put("priority", "3");
        SAMPLES.put("features",
                "[{\"name\":\"PROBE-F\",\"description\":\"fd\",\"priority\":1}]");
        SAMPLES.put("userStories",
                "[{\"title\":\"T2\",\"description\":\"s2\",\"featureRef\":\"PROBE-F\"}]");
        SAMPLES.put("featureRef", "\"PROBE-F\"");
        SAMPLES.put("categoryEpic", "\"Epic-探针\"");
        SAMPLES.put("requirement", "\"R-探针\"");
        SAMPLES.put("painPoint", "\"痛点-探针\"");
        SAMPLES.put("createdDate", "\"2026-11-14\"");
        SAMPLES.put("investCheck",
                "{\"independent\":true,\"testable\":false}");
        SAMPLES.put("traceability",
                "[{\"sourceRequirement\":\"R1\",\"featureRefs\":[\"PROBE-F\"],"
                        + "\"storyTitles\":[\"T2\"],\"coverage\":\"Fully\"}]");
    }

    private static String sample(String field) {
        String v = SAMPLES.get(field);
        if (v == null) {
            throw new AssertionError("缺少样例值：" + field + "，请补进 SAMPLES 表");
        }
        return v;
    }

    // ================================================================= ①③ 探针

    private static String probeReview(String field) {
        String json = field == null ? "{}" : "{\"" + field + "\":" + sample(field) + "}";
        try {
            return String.valueOf(MAPPER.readValue(json, ReviewOutput.class));
        } catch (IOException e) {
            return "BIND-ERROR: " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private static String probeSpecReview(String field) {
        String json = field == null ? "{}" : "{\"" + field + "\":" + sample(field) + "}";
        try {
            return String.valueOf(MAPPER.readValue(json, SpecReviewDraft.class));
        } catch (IOException e) {
            return "BIND-ERROR: " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    // ================================================================= ④ 探针

    /**
     * ④ 有<b>两条</b>绑定路径，必须分别验：
     * SKILL 形状（{@code {features[], userStories[]}}）走 {@link SkillOutputAdapter#toFeatureDrafts}
     * 的结构适配，schema 形状（扁平数组）走 {@code FeatureDraft[]} 反序列化。
     *
     * <p>同一字段可能落在不同层级（{@code description} schema 里 feature 与 story 都有），
     * 因此每个字段都试<b>所有合法落点</b>，任一落点让结果变化即算「认得出」——
     * 判定的是「绑定侧有没有为这个字段留位置」，不是「这个位置放对了没有」。</p>
     */
    private static String probeFeatureStory(String field) {
        String baselineSkill = bindSkillShape(skillShapedJson(null, null, null));
        String baselineSchema = bindSchemaShape(schemaShapedJson(null, null));

        if (field == null) {
            return baselineSkill + " / " + baselineSchema;
        }

        // 骨架完全相同，只在某一个合法落点插入这一个字段。这样结果差异只能来自该字段，
        // 不会像「多加一个 features 数组」那样把结构差异误当成字段被识别。
        List<String> skillCandidates = List.of(
                skillShapedJson(kv(field), null, null),   // 根层
                skillShapedJson(null, kv(field), null),   // feature 层
                skillShapedJson(null, null, kv(field)));  // story 层
        List<String> schemaCandidates = List.of(
                schemaShapedJson(kv(field), null),        // feature 层
                schemaShapedJson(null, kv(field)));       // story 层

        StringBuilder diff = new StringBuilder();
        for (String json : skillCandidates) {
            String got = bindSkillShape(json);
            if (!got.equals(baselineSkill)) {
                diff.append("[SKILL形状] ").append(got).append(' ');
            }
        }
        for (String json : schemaCandidates) {
            String got = bindSchemaShape(json);
            if (!got.equals(baselineSchema)) {
                diff.append("[schema形状] ").append(got).append(' ');
            }
        }
        // 任一落点让结果变化 → 绑定侧为这个字段留了位置
        return diff.length() > 0 ? diff.toString().trim() : baselineSkill + " / " + baselineSchema;
    }

    /**
     * ④ SKILL 形状的固定骨架：一个 feature + 一个 story。三个参数分别是要写入
     * 根层 / feature 层 / story 层的 {@code "字段":值} 片段。
     *
     * <p>插入的片段一律放在对象<b>末尾</b>：同名字段（{@code name}/{@code description}/
     * {@code title}/{@code features}）会<b>覆盖</b>骨架里的占位值而不是被占位值覆盖，
     * 探针才是「把这个字段设成样例值」而不是「加一个被忽略的重复键」。</p>
     */
    private static String skillShapedJson(String root, String feature, String story) {
        return "{"
                + "\"features\":[{\"name\":\"F1\",\"description\":\"d1\""
                + (feature == null ? "" : "," + feature) + "}],"
                + "\"userStories\":[{\"title\":\"T1\",\"description\":\"s1\""
                + (story == null ? "" : "," + story) + "}]"
                + (root == null ? "" : "," + root) + "}";
    }

    /** ④ schema 形状（扁平数组）的固定骨架：一个 feature 含一个 story。片段同样放末尾覆盖。 */
    private static String schemaShapedJson(String feature, String story) {
        return "[{\"name\":\"F1\",\"description\":\"d1\",\"stories\":[{\"title\":\"T1\","
                + "\"description\":\"s1\",\"acs\":[],\"storyPoint\":0,\"taskTemplateId\":0,"
                + "\"priority\":2"
                + (story == null ? "" : "," + story) + "}]"
                + (feature == null ? "" : "," + feature) + "}]";
    }

    /** 把字段名变成 {@code "字段":样例值} 片段，供上面的骨架插入。 */
    private static String kv(String field) {
        return "\"" + field + "\":" + sample(field);
    }

    private static String bindSkillShape(String json) {
        List<FeatureDraft> drafts = SkillOutputAdapter.toFeatureDrafts(json);
        return String.valueOf(drafts);
    }

    private static String bindSchemaShape(String json) {
        try {
            return Arrays.toString(MAPPER.readValue(json, FeatureDraft[].class));
        } catch (IOException e) {
            return "BIND-ERROR: " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    // ================================================================= 字段集解析

    /** 从 {@link AiOutputSchemas#of} 的 JSON 里递归收集所有 {@code properties} 键。 */
    static Set<String> schemaFieldNames(SkillStageEnum stage) {
        String schema = AiOutputSchemas.of(stage);
        assumeTrue(schema != null, "阶段 " + stage + " 没有 JSON schema（Markdown 阶段），跳过");
        JsonNode root;
        try {
            root = MAPPER.readTree(schema);
        } catch (IOException e) {
            throw new AssertionError("阶段 " + stage + " 的 schema 不是合法 JSON：" + e.getMessage(), e);
        }
        Set<String> out = new TreeSet<>();
        collectProperties(root, out);
        return out;
    }

    private static void collectProperties(JsonNode node, Set<String> out) {
        if (node == null || node.isMissingNode()) {
            return;
        }
        JsonNode props = node.get("properties");
        if (props != null && props.isObject()) {
            props.fields().forEachRemaining(e -> {
                out.add(e.getKey());
                collectProperties(e.getValue(), out);
            });
        }
        JsonNode items = node.get("items");
        if (items != null) {
            collectProperties(items, out);
        }
    }

    /**
     * 从 SKILL.md「输出约束」一节解析字段名。
     *
     * <p>只取每个项目符号<b>冒号之前</b>的反引号标识符：冒号之后是说明文字，里面的
     * {@code name}/{@code score}/{@code comment} 是嵌套对象的属性名，不是本层字段。
     * 一行可能声明多个（如 ③ 的 {@code `traceabilityGaps`、`nfrGaps`、`clarificationQuestions`}）。</p>
     */
    static Set<String> skillFieldNames(Path md) {
        List<String> lines;
        try {
            lines = Files.readAllLines(md, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("读不了 SKILL.md：" + md, e);
        }
        Set<String> out = new TreeSet<>();
        boolean inSection = false;
        for (String raw : lines) {
            String line = raw.stripTrailing();
            if (line.startsWith("## ")) {
                inSection = line.startsWith(SECTION);
                continue;
            }
            if (!inSection) {
                continue;
            }
            String trimmed = line.stripLeading();
            if (!trimmed.startsWith("- ")) {
                continue;
            }
            String body = trimmed.substring(2);
            int cut = indexOfAny(body, '：', ':');
            String head = cut >= 0 ? body.substring(0, cut) : body;
            out.addAll(backticked(head));
        }
        assertFalse(out.isEmpty(), "没有从 " + md + " 解析出任何字段，解析规则可能已失效");
        return out;
    }

    private static int indexOfAny(String s, char a, char b) {
        int i = s.indexOf(a);
        int j = s.indexOf(b);
        if (i < 0) {
            return j;
        }
        if (j < 0) {
            return i;
        }
        return Math.min(i, j);
    }

    private static List<String> backticked(String s) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (true) {
            int open = s.indexOf('`', i);
            if (open < 0) {
                break;
            }
            int close = s.indexOf('`', open + 1);
            if (close < 0) {
                break;
            }
            String token = s.substring(open + 1, close).trim();
            if (token.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                out.add(token);
            }
            i = close + 1;
        }
        return out;
    }

    // ================================================================= SKILL.md 定位

    private static List<Path> skillMdCandidates(String skillCode) {
        return List.of(
                Path.of("..", "docs", "e2e-trial-20261109", "skills", skillCode, "SKILL.md"),
                Path.of("docs", "e2e-trial-20261109", "skills", skillCode, "SKILL.md"));
    }

    private static Path skillMd(String skillCode) {
        for (Path p : skillMdCandidates(skillCode)) {
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }
}
