package com.bank.aird.ai;

import com.bank.aird.enums.SkillStageEnum;

/**
 * 输出 Schema 与输出类型（方案 §5.4）。
 *
 * <p><b>为什么 Schema 写在代码里</b>：{@code skill_version.output_schema_json} 全仓
 * <b>从未被写入过</b>（setter 0 处），依赖它等于依赖一个恒为 null 的字段，真实链路第一次跑就会
 * 因为没有 Schema 而无法约束模型输出。规则是：代码内置优先，DB 非空时覆盖（给后续运营留口子）。</p>
 *
 * <p><b>输出类型必须分对</b>：②⑪ 是 Markdown 长文档，若误加 JSON 契约，模型会返回
 * {@code <<<JSON {"markdown":"..."}JSON>>>}，整篇需规不可用。</p>
 */
public final class AiOutputSchemas {

    private AiOutputSchemas() {
    }

    /** 该阶段的输出形态。 */
    public enum OutputKind {
        /** 结构化 JSON（走解析链 + JSON 契约）。 */
        JSON,
        /** Markdown 长文档（不加 JSON 契约）。 */
        MARKDOWN
    }

    /** 输出类型（②⑪ Markdown，其余 JSON）。 */
    public static OutputKind kindOf(SkillStageEnum stage) {
        if (stage == null) {
            return OutputKind.MARKDOWN;
        }
        return switch (stage) {
            case SPEC_GENERATE, TEST_REPORT -> OutputKind.MARKDOWN;
            default -> OutputKind.JSON;
        };
    }

    /** 内置 Schema（JSON 阶段）；Markdown 阶段返回 null。 */
    public static String of(SkillStageEnum stage) {
        if (stage == null || kindOf(stage) == OutputKind.MARKDOWN) {
            return null;
        }
        return switch (stage) {
            case REQUIREMENT_REVIEW -> """
                    {"type":"object","required":["score","decision","p0Open","p1Open",
                     "dimensions","p0Issues","p1Issues","reviewOpinion",
                     "modificationSuggestions","clarificationQuestions"],
                     "properties":{
                       "score":{"type":"number","description":"0-100 的综合评分"},
                       "decision":{"type":"string","enum":["READY","CONDITIONAL","NOT_READY"]},
                       "p0Open":{"type":"integer","minimum":0},
                       "p1Open":{"type":"integer","minimum":0},
                       "dimensions":{"type":"array","items":{"type":"object"}},
                       "p0Issues":{"type":"array","items":{"type":"string"}},
                       "p1Issues":{"type":"array","items":{"type":"string"}},
                       "reviewOpinion":{"type":"string"},
                       "modificationSuggestions":{"type":"array","items":{"type":"string"}},
                       "clarificationQuestions":{"type":"array","items":{"type":"string"}}}}""";
            case SPEC_REVIEW -> """
                    {"type":"object","required":["score","decision","issues","suggestions","summary"],
                     "properties":{
                       "score":{"type":"number","minimum":0,"maximum":100},
                       "decision":{"type":"string"},
                       "issues":{"type":"array","items":{"type":"string"}},
                       "suggestions":{"type":"array","items":{"type":"string"}},
                       "summary":{"type":"string"}}}""";
            case FEATURE_STORY_GENERATE -> """
                    {"type":"array","items":{"type":"object",
                     "required":["name","description","stories"],
                     "properties":{
                       "name":{"type":"string"},
                       "description":{"type":"string"},
                       "stories":{"type":"array","items":{"type":"object",
                         "required":["title","description","acs","storyPoint","taskTemplateId","priority"],
                         "properties":{
                           "title":{"type":"string"},
                           "description":{"type":"string"},
                           "acs":{"type":"array","items":{"type":"string"}},
                           "storyPoint":{"type":"integer"},
                           "taskTemplateId":{"type":"integer"},
                           "priority":{"type":"integer","minimum":1,"maximum":5}}}}}}}""";
            case CODE_GENERATE, UNIT_TEST_GENERATE, API_CASE_GENERATE ->
                    fileResultsSchema();
            case CODE_REVIEW, UNIT_TEST_VERIFY, API_TEST ->
                    reviewSchema();
            default -> null;
        };
    }

    /** ⑤⑥⑦ 生成类：文件级结果。 */
    private static String fileResultsSchema() {
        return """
                {"type":"object","required":["files"],
                 "properties":{"files":{"type":"array","items":{"type":"object",
                   "required":["path","content"],
                   "properties":{
                     "path":{"type":"string"},
                     "content":{"type":"string"},
                     "language":{"type":"string"}}}}}}""";
    }

    /** ⑤⑥⑦ 评审类：通过与否 + 问题清单。 */
    private static String reviewSchema() {
        return """
                {"type":"object","required":["passed","issues","summary"],
                 "properties":{
                   "passed":{"type":"boolean","description":"是否达到放行标准"},
                   "issues":{"type":"array","items":{"type":"string"}},
                   "summary":{"type":"string"}}}""";
    }

    /** Markdown 契约（②⑪）；JSON 阶段用 {@link AiPromptEnhancer 的 outputContract}。 */
    public static String markdownContract() {
        return "\n\n【输出格式】\n"
                + "1. 直接输出 Markdown 正文，不要包裹 ``` 代码块，不要写任何解释性开场白或结尾。\n"
                + "2. 使用 # / ## / ### 分章节；表格用标准 Markdown 表格语法。\n"
                + "3. 内容必须基于【输入数据】中的需求原文；原文没有的信息写「待澄清」，不得编造。\n";
    }
}
