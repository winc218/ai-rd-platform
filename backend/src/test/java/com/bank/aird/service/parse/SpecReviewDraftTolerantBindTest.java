package com.bank.aird.service.parse;

import com.bank.aird.config.AiParseConfig;
import com.bank.aird.ai.model.SpecReviewDraft;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ③ 需规预评审：<b>我们接不住自己写的 SKILL 契约</b>的回归护栏。
 *
 * <p><b>失败形态与 ① 不同</b>：① 是「绑成了残缺对象」，③ 是<b>直接绑不上</b>——
 * SKILL 的 {@code issues} 是对象数组（每项含 {@code severity}/{@code category}/{@code blocking}），
 * 而 {@code SpecReviewDraft.issues} 是 {@code List<String>}，Jackson 抛
 * {@code MismatchedInputException: Cannot deserialize value of type java.util.ArrayList
 * from Object value}，{@code bind()} 吞成 null → 整个 ③ 阶段 502。</p>
 *
 * <p><b>这属于类型冲突，不是键名差异</b>：{@code @JsonAlias} 与容错 mapper 都救不了，
 * 必须有一个反序列化层把对象渲染成文字。已用一次性程序验证：把 {@code issues} 换成字符串
 * 数组后同一份输入就能绑上，证明卡点确实是这一处。</p>
 *
 * <p><b>为什么不改 record 类型</b>：③ 的口径是「AI 出意见、人最终拍板」，展示侧本就是文字
 * 列表；改类型会连带动 Mock 基线、{@code SpecDocService.preReview} 的 VO 形状与前端。
 * 代价是丢字段级细节（{@code blocking}/{@code category} 等只剩文案），这是已知限制。</p>
 */
class SpecReviewDraftTolerantBindTest {

    /** e2e_spec_review/SKILL.md「输出约束」原样逐字段构造。 */
    private static final String SPEC_REVIEW_SKILL = """
            {"decision":"CONDITIONAL_PASS",
             "summary":"主体可交付，存在两处规格缺口",
             "reviewedArtifact":{"requirementId":"REQ-1","title":"批量转账通知","version":null},
             "issues":[{"id":"S-1","severity":"Major","category":"完整性","requirementRef":null,
                        "evidence":"缺少超时配置","impact":"可能超时","recommendation":"补充超时配置",
                        "blocking":true},
                       {"id":"S-2","severity":"Minor","category":"一致性","requirementRef":"REQ-1",
                        "evidence":"名词不统一","impact":"理解成本","recommendation":"统一术语",
                        "blocking":false}],
             "requirementCoverage":{"upstreamTotal":10,"fullyCovered":8,"partiallyCovered":2,
                                    "notCovered":0,"orphanReferences":[]},
             "traceabilityGaps":[],"nfrGaps":["超时未定义"],
             "clarificationQuestions":["超时后是否重试？"],
             "previousCommentsResolution":[]}""";

    private final AiStructuredOutputService service = serviceWithDefaults();

    private static AiStructuredOutputService serviceWithDefaults() {
        AiParseConfig cfg = new AiParseConfig(new MockEnvironment());
        return new AiStructuredOutputService(new ResilientJsonParser(cfg),
                new ParseQualityRecorder(null, cfg, new com.bank.aird.common.IdGenerator()),
                new AiPromptEnhancer(), cfg);
    }

    @Test
    void specReviewSkillOutputMustBindInsteadOfReturningNull() {
        var parsed = service.parseStage(AiStructuredOutputService.STAGE_SPEC_REVIEW, 1L, "deepseek-flash",
                SPEC_REVIEW_SKILL, SpecReviewDraft.class, null, false);

        assertNotNull(parsed.value(),
                "③ SKILL 原样输出必须能绑定；返回 null 会让整个需规预评审 502");
        assertEquals("CONDITIONAL_PASS", parsed.value().decision());
        assertEquals("主体可交付，存在两处规格缺口", parsed.value().summary());
    }

    @Test
    void objectIssuesAreRenderedIntoReadableLinesInsteadOfDropped() {
        var parsed = service.parseStage(AiStructuredOutputService.STAGE_SPEC_REVIEW, 1L, "deepseek-flash",
                SPEC_REVIEW_SKILL, SpecReviewDraft.class, null, false);

        assertNotNull(parsed.value());
        assertEquals(2, parsed.value().issues().size(),
                "两条 issue 都要保留；整条丢掉等于把 AI 发现的问题抹平");

        // 渲染格式固定，便于人工比对与回归断言：级别、分类、描述、建议、阻断标记都要在
        String first = parsed.value().issues().get(0);
        assertTrue(first.contains("[Major]"), "级别必须保留，否则人无法判断轻重：" + first);
        assertTrue(first.contains("[完整性]"), "分类必须保留：" + first);
        assertTrue(first.contains("缺少超时配置"), "问题描述必须保留：" + first);
        assertTrue(first.contains("补充超时配置"), "建议必须保留：" + first);
        assertTrue(first.contains("（阻断）"), "阻断标记必须保留：" + first);

        assertTrue(parsed.value().issues().get(1).contains("（非阻断）"),
                "非阻断要能和阻断区分开，否则人工审阅时会误判优先级");
    }

    @Test
    void stringIssuesStillBindForBackwardCompatibility() {
        // 旧 schema（也是平台 AiOutputSchemas 的形状）给字符串数组，不能因为加了适配就反过来坏掉
        String legacy = """
                {"score":"76","decision":"CONDITIONAL_PASS","summary":"可交付",
                 "issues":["缺少超时配置"],"suggestions":["补超时"]}""";

        var parsed = service.parseStage(AiStructuredOutputService.STAGE_SPEC_REVIEW, 1L, "deepseek-flash",
                legacy, SpecReviewDraft.class, null, false);

        assertNotNull(parsed.value());
        assertEquals("76", parsed.value().score());
        assertEquals(1, parsed.value().issues().size());
        assertEquals("缺少超时配置", parsed.value().issues().get(0),
                "字符串条目应原样保留，不应被渲染包装");
    }
}
