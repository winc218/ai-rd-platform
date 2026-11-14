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
                       "decision":{"type":"string",
                         "enum":["PASS","CONDITIONAL_PASS","REJECT"],
                         "description":"PASS=建议通过；CONDITIONAL_PASS=需修订后复审；REJECT=建议打回。只有这三个值"},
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
            case CODE_REVIEW ->
                    reviewSchema();
            case UNIT_TEST_VERIFY, API_TEST ->
                    verifySchema();
            default -> null;
        };
    }

    /**
     * ⑤ 代码生成 / ⑦ 单测生成：文件级结果，<b>按 SKILL 契约</b>（{@code e2e_code_generate/SKILL.md}「输出约束」、
     * {@code e2e_unit_test_generate/SKILL.md}「输出约束」）。
     *
     * <p><b>为什么改成 SKILL 的字段名</b>：这段 schema 由 {@link PromptAssembler} 拼进 system prompt，
     * 而同一 prompt 里的 SKILL 正文要求 {@code fileName/changeType/storyRefs/taskRefs}。原 schema 写
     * {@code path/language}，等于同一条提示里给模型两套互相矛盾的字段名（卡点 A），模型给哪套都「合规」。
     * 外部契约（SKILL.md）是被独立维护的一方，平台应服从它；因此<b>主字段用 SKILL 命名</b>，
     * 同时保留 {@code path}/{@code language} 作为<b>兼容别名</b>写在 properties 里——
     * 这样按旧 schema 缓存的调用方式或历史 Skill 版本仍能被接受，由
     * {@link SkillOutputAdapter#toFileResults} / {@link SkillOutputAdapter#normalizeFileNames} 统一兜底。
     * {@code required} 只保留 {@code content}：文件名允许缺（适配器会补 {@code unknown-<i>}），
     * 但内容缺了就没有可落库的东西。</p>
     *
     * <p><b>已知未对齐（本轮不做）</b>：⑨ {@code e2e_api_case_generate} 的 SKILL 输出是
     * {@code cases[]/coverageMatrix/traceability}，根本不是文件级结构。要真对齐得同时改
     * {@code RealAiGateway.parseFiles}（只认 {@code files} 数组）与落库结构，属于第 2 步的范围。
     * ⑨ 目前不在真实执行名单里，先用本 schema，避免本轮扩面。</p>
     */
    private static String fileResultsSchema() {
        return """
                {"type":"object","required":["files"],
                 "properties":{
                   "summary":{"type":"string"},
                   "files":{"type":"array","items":{"type":"object",
                     "required":["content"],
                     "properties":{
                       "fileName":{"type":"string","description":"目标文件路径（相对仓库根），优先"},
                       "path":{"type":"string","description":"fileName 的兼容别名"},
                       "changeType":{"type":"string","enum":["CREATE","MODIFY"]},
                       "content":{"type":"string"},
                       "language":{"type":"string"},
                       "targetClass":{"type":"string","description":"⑦ 单测生成的目标类"},
                       "storyRefs":{"type":"array","items":{"type":"string"}},
                       "taskRefs":{"type":"array","items":{"type":"string"}},
                       "testNames":{"type":"array","items":{"type":"string"}}}}}}}""";
    }

    /**
     * ⑥ 代码评审：按 SKILL 契约（{@code e2e_code_review/SKILL.md}「输出约束」）。
     *
     * <p><b>这处曾经最危险（卡点 C）</b>：SKILL 给的是顶层 {@code overallPassed}，原 schema 要 {@code passed}。
     * 两条指令并存时模型照 SKILL 输出，而 {@code RealAiGateway} 用 {@code Map.class} 解析<b>永不报错</b>，
     * 于是 {@code verdict.get("passed")} 恒为 {@code null} → 评审永远不通过、且不留任何痕迹。
     * 现在 schema 主字段改为 {@code overallPassed}（与 SKILL 一致），{@code passed} 保留为兼容别名；
     * 读取侧统一走 {@link SkillOutputAdapter#toReviewVerdict}（{@code overallPassed} 优先、缺失返回 null 交调用方 fail-closed）。</p>
     */
    private static String reviewSchema() {
        return """
                {"type":"object","required":["overallPassed","summary"],
                 "properties":{
                   "overallPassed":{"type":"boolean",
                     "description":"所有文件均通过且无未闭环 Blocker/Critical 时才为 true"},
                   "passed":{"type":"boolean","description":"overallPassed 的兼容别名"},
                   "summary":{"type":"string"},
                   "issues":{"type":"array","items":{"type":"object",
                     "properties":{
                       "id":{"type":"string"},
                       "severity":{"type":"string","enum":["Blocker","Critical","Major","Minor"]},
                       "fileName":{"type":"string"},
                       "location":{"type":"string"},
                       "evidence":{"type":"string"},
                       "impact":{"type":"string"},
                       "recommendation":{"type":"string"},
                       "status":{"type":"string","enum":["OPEN","RESOLVED"]}}}},
                   "files":{"type":"array","items":{"type":"object",
                     "properties":{
                       "fileName":{"type":"string"},
                       "score":{"type":"number","minimum":0,"maximum":100},
                       "passed":{"type":"boolean"},
                       "issues":{"type":"array","items":{"type":"string"}},
                       "detailText":{"type":"string"}}}}}}""";
    }

    /**
     * ⑧ 单测验证 / ⑩ 接口测试：按 SKILL 契约（{@code e2e_unit_test_verify/SKILL.md}、
     * {@code e2e_api_test/SKILL.md}「输出约束」）。
     *
     * <p><b>为什么要单独一份，不能复用 {@link #reviewSchema()}</b>：这两个阶段的结论字段是
     * {@code status}（{@code PASS/FAIL/NOT_VERIFIED}）加 {@code gateResults}，不是 {@code overallPassed}。
     * 复用代码评审 schema 会让 prompt 再次与 SKILL 打架——那正是卡点 A 的成因。</p>
     *
     * <p>合并 ⑧⑩ 为一份：两者的公共核心相同（{@code status/summary/evidence/files/gateResults/limitations}），
     * ⑩ 多出的 {@code environment/caseResults/coverage/contractViolations} 作为可选属性列出。
     * <b>只声明结构，不制造数字</b>：{@code metrics} 各指标在 SKILL 里明确「没有证据填 null」，
     * 因此这里不设 minimum，也不要求必有——聚合侧（{@code PipelineService}）缺指标时按 0.0 并标注未采集，
     * 不允许为了好看补值。</p>
     *
     * <p><b>TODO（放开 ⑧⑩ 真跑之前必须做）</b>：⑧⑩ 的结论字段是 {@code status}
     * （{@code PASS}/{@code FAIL}/{@code NOT_VERIFIED}），而 {@code SkillOutputAdapter.toReviewVerdict}
     * 目前只认 {@code overallPassed} / {@code passed}，<b>根本不读 status</b>。
     * 若直接把这些阶段加进 {@code AiStagePolicy.REAL_STAGES}，会重现卡点 C 的同类错位：
     * 模型按 SKILL 给 {@code status: PASS} → 适配器判「无结论字段」→ fail-closed 502。
     * 所以必须先补一层 status → passed 的映射，并明确 {@code NOT_VERIFIED} 不得映射为通过
     *（应保持缺失或按未通过处理）。本文件只声明 schema，不含判定逻辑，判定补在适配器里。</p>
     */
    private static String verifySchema() {
        return """
                {"type":"object","required":["status","summary"],
                 "properties":{
                   "status":{"type":"string","enum":["PASS","FAIL","NOT_VERIFIED"]},
                   "summary":{"type":"string"},
                   "environment":{"type":"object"},
                   "evidence":{"type":"object"},
                   "files":{"type":"array","items":{"type":"object",
                     "properties":{
                       "fileName":{"type":"string"},
                       "metrics":{"type":"object","description":"无证据的指标填 null，不得补造"},
                       "passed":{"type":"boolean"},
                       "detailText":{"type":"string"}}}},
                   "caseResults":{"type":"array","items":{"type":"object"}},
                   "coverage":{"type":"object"},
                   "gateResults":{"type":"array","items":{"type":"object",
                     "properties":{
                       "name":{"type":"string"},
                       "threshold":{"type":"string"},
                       "actual":{"type":"string"},
                       "unit":{"type":"string"},
                       "result":{"type":"string","enum":["PASS","FAIL","NOT_VERIFIED"]}}}},
                   "contractViolations":{"type":"array","items":{"type":"object"}},
                   "failures":{"type":"array","items":{"type":"object"}},
                   "limitations":{"type":"array","items":{"type":"string"}},
                   "assumptions":{"type":"array","items":{"type":"string"}}}}""";
    }

    /** Markdown 契约（②⑪）；JSON 阶段用 {@link AiPromptEnhancer 的 outputContract}。 */
    public static String markdownContract() {
        return "\n\n【输出格式】\n"
                + "1. 直接输出 Markdown 正文，不要包裹 ``` 代码块，不要写任何解释性开场白或结尾。\n"
                + "2. 使用 # / ## / ### 分章节；表格用标准 Markdown 表格语法。\n"
                + "3. 内容必须基于【输入数据】中的需求原文；原文没有的信息写「待澄清」，不得编造。\n";
    }
}
