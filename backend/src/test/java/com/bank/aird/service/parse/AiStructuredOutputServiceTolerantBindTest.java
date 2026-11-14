package com.bank.aird.service.parse;

import com.bank.aird.ai.model.ReviewOutput;
import com.bank.aird.config.AiParseConfig;
import com.bank.aird.enums.DecisionEnum;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>合法输出被我们自己判死/判残</b>的回归护栏（第 3 步）。
 *
 * <p>这条缺陷有两种表现，根因不同，必须分开钉住：</p>
 * <ol>
 *   <li><b>退级</b>：解析链两级 mapper 都是裸 {@code new ObjectMapper()}，默认开着
 *       {@code FAIL_ON_UNKNOWN_PROPERTIES}。模型即使完全按平台 schema 输出，只要多给一个
 *       schema 没声明的键（而 SKILL 恰恰要求 {@code assumptions}/{@code alternatives}），
 *       {@code binds()} 就判 L1 不成立 → 一路退到 L4 字段级正则。</li>
 *   <li><b>残缺绑定</b>：L4 的 {@code extractByFields} 按目标 record 的<b>组件名</b>正则抽取，
 *       只认 {@code score/decision/p0Open/...} 这些平台名。SKILL 给的
 *       {@code conclusion}/{@code p0_open_count}/{@code review_opinion} 一个都抽不到，
 *       于是重组出的 JSON 只剩半截，绑定「成功」但字段为 null，{@code parseLevel=4}
 *       被当作「成功降级」放行。</li>
 * </ol>
 *
 * <p><b>为什么第 2 种更危险</b>：返回 null 会触发 502，用户知道要重试；残缺绑定则是
 * 评审记录正常入库、页面显示「78 分 / 决策- / P0 未闭环 0」，用户读成「78 分零问题」。
 * 所以断言不能只查 {@code value != null}，必须查<b>关键字段真的有值</b>。</p>
 */
class AiStructuredOutputServiceTolerantBindTest {

    /** e2e_requirement_review/SKILL.md「输出约束」原样逐字段构造（snake_case）。 */
    private static final String REQUIREMENT_REVIEW_SKILL = """
            {"score":78,
             "conclusion":"needs_clarification",
             "p0_open_count":1,
             "p1_open_count":2,
             "review_opinion":"业务主流程清楚，但失败分支与权限边界未定义，需澄清后再进需规。",
             "modification_suggestions":["补充转账失败的处理路径","明确各角色可见范围"],
             "clarification_questions":["失败后是否重试？","运营是否需要查看全部记录？"],
             "dimensions":[{"name":"业务完整性","score":75,"comment":"主流程齐全，异常分支缺失"},
                           {"name":"可测性","score":82,"comment":"验收标准可量化"}],
             "issues":[{"id":"I-1","severity":"P0","dimension":"业务完整性","evidence":"无失败分支",
                        "impact":"失败时用户无感知","recommendation":"补失败流程","status":"OPEN"},
                       {"id":"I-2","severity":"P1","dimension":"可测性","evidence":"缺量化指标",
                        "impact":"无法验收","recommendation":"补指标","status":"OPEN"},
                       {"id":"I-3","severity":"P1","dimension":"可测性","evidence":"缺回归范围",
                        "impact":"漏测风险","recommendation":"补范围","status":"OPEN"}],
             "assumptions":["运营后台已有权限"],
             "alternatives":[]}""";

    /** 平台 schema + 模型顺手多给一个 SKILL 要求的键（Chief 实测能复现的那条）。 */
    private static final String CAMEL_CASE_PLUS_EXTRA_KEY = """
            {"score":88,"decision":"READY","p0Open":0,"p1Open":1,
             "dimensions":[{"name":"完整性","score":90,"comment":"齐全"}],
             "p0Issues":[],"p1Issues":["补充失败提示"],
             "reviewOpinion":"可以进入需规","modificationSuggestions":[],"clarificationQuestions":[],
             "assumptions":["运营后台已有权限"]}""";

    private final AiStructuredOutputService service = serviceWithDefaults();

    /** 与 {@link AiStructuredOutputRetryTest} 同一套装配：requirementId 传 null 以短路质量记录。 */
    private static AiStructuredOutputService serviceWithDefaults() {
        AiParseConfig cfg = new AiParseConfig(new org.springframework.mock.env.MockEnvironment());
        return new AiStructuredOutputService(new ResilientJsonParser(cfg),
                new ParseQualityRecorder(null, cfg, new com.bank.aird.common.IdGenerator()),
                new AiPromptEnhancer(), cfg);
    }

    @Test
    void extraUnknownKeyMustNotDowngradeToL4() {
        var parsed = service.parseStage(AiStructuredOutputService.STAGE_REQ_REVIEW, 1L, "deepseek-flash",
                CAMEL_CASE_PLUS_EXTRA_KEY, ReviewOutput.class, null, false);

        // 多给一个 schema 没声明的键是模型守规矩的表现（SKILL 要求它给），不该被判成降级
        assertTrue(parsed.level() <= 2,
                "多一个未知键不应退到 L4 字段级正则，实际 L" + parsed.level()
                        + "（L4 会按组件名重组，把不认识的键丢掉，结果看起来成功但字段残缺）");
        assertNotNull(parsed.value());
        assertEquals(new java.math.BigDecimal("88"), parsed.value().score());
        assertEquals(DecisionEnum.READY, parsed.value().decision());
        assertEquals(1, parsed.value().p1Open());
    }

    @Test
    void requirementReviewSkillOutputMustKeepDecisionAndCounts() {
        var parsed = service.parseStage(AiStructuredOutputService.STAGE_REQ_REVIEW, 1L, "deepseek-flash",
                REQUIREMENT_REVIEW_SKILL, ReviewOutput.class, null, false);

        assertTrue(parsed.level() <= 2, "SKILL 原样输出应能直接绑定，实际 L" + parsed.level());
        ReviewOutput out = parsed.value();
        assertNotNull(out, "SKILL 原样输出必须能被绑定，不能返回 null");
        // 这四处正是「78 分零问题」画面里空掉的地方
        assertNotNull(out.decision(), "decision 为空 → 页面上决策标签是灰色的「-」");
        assertEquals(1, out.p0Open(), "P0 计数为空 → requirement.p0Unclosed=0，读成零问题");
        assertEquals(2, out.p1Open());
        assertNotNull(out.reviewOpinion(), "评审意见为空 → 用户看到有分数但没理由");
        assertEquals(1, out.p0Issues().size(), "SKILL 的 issues 是统一数组带 severity，须按级别派生");
        assertEquals(2, out.p1Issues().size());
    }

    @Test
    void decisionEnumAcceptsSkillVocabulary() {
        // SKILL 的 conclusion 取值是 develop_ready/needs_clarification/not_recommended，
        // 平台 DecisionEnum 只有 READY/CONDITIONAL/NOT_READY；不接受就会抛 InvalidFormatException
        // 把整条绑定打掉（连带 score 也没了）。
        String json = """
                {"score":85,"decision":"develop_ready","p0Open":0,"p1Open":0,
                 "dimensions":[],"p0Issues":[],"p1Issues":[]}""";
        var parsed = service.parseStage(AiStructuredOutputService.STAGE_REQ_REVIEW, 1L, "deepseek-flash",
                json, ReviewOutput.class, null, false);

        assertNotNull(parsed.value());
        assertEquals(DecisionEnum.READY, parsed.value().decision());
    }
}
