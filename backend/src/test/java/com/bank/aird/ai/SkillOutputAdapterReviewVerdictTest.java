package com.bank.aird.ai;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>⑥⑧⑩ 评审侧：卡点 C 的回归护栏</b>（v1.2 最危险的静默失败）。
 *
 * <p><b>真实缺陷</b>：SKILL {@code e2e_code_review/SKILL.md:55-64} 输出的是
 * {@code overallPassed}（顶层布尔）+ {@code issues}（对象数组，每项 8 字段），
 * 而平台 {@code AiOutputSchemas.reviewSchema()} 要求 {@code passed} + {@code issues}（字符串数组）。
 * {@code RealAiGateway.fileResults} 用 {@code Map.class} 解析，<b>永不报错</b>，
 * 于是 {@code revParsed.value()} 非空、{@code verdict.get("passed")} 恒 null
 * → {@code reviewPassed} 恒 false，而且<b>一条错误痕迹都没有</b>。</p>
 *
 * <p>本类钉死三件事：{@code overallPassed} 必须能映射成 {@code passed}；
 * 两个都给出时 {@code overallPassed} 优先；评审未通过时不能被误判成通过。</p>
 */
class SkillOutputAdapterReviewVerdictTest {

    /** SKILL 原样输出（e2e_code_review/SKILL.md:55-64 的字段集）。 */
    private static final String SKILL_OUTPUT = """
            {"summary":"实现完整，无阻断问题",
             "specCompliance":[{"requirementRef":"US-1","status":"MET","evidence":"TransferService.java:20"}],
             "qualityAssessment":{"readability":"良好","complexity":"低","security":"无风险","maintainability":"良好"},
             "files":[{"fileName":"src/main/java/com/bank/gen/TransferService.java","score":92,
                       "passed":true,"issues":[],"detailText":"结构清晰"}],
             "issues":[],
             "verificationEvidence":{"provided":false,"commands":[],"exitCodes":[],"limitations":["未提供执行证据"]},
             "strengths":["异常分支覆盖完整"],
             "overallPassed":true}""";

    @Test
    void skillOutputMapsOverallPassedToPassed() {
        Map<String, Object> verdict = SkillOutputAdapter.toReviewVerdict(SKILL_OUTPUT);

        assertNotNull(verdict, "SKILL 原样输出必须能被适配（否则就是卡点 C）");
        assertEquals(Boolean.TRUE, verdict.get("passed"),
                "overallPassed=true 必须映射成 passed=true，否则 reviewPassed 恒 false");
    }

    @Test
    void overallPassedTakesPrecedenceWhenBothPresent() {
        // 两个都给且矛盾时，以 overallPassed 为准（SKILL 是外部契约）
        String raw = """
                {"overallPassed":true,"passed":false,"issues":[],"summary":"两者矛盾"}""";

        Map<String, Object> verdict = SkillOutputAdapter.toReviewVerdict(raw);

        assertEquals(Boolean.TRUE, verdict.get("passed"));
    }

    @Test
    void fallsBackToPassedWhenOverallPassedAbsent() {
        // 兼容仍按平台旧 Schema 输出的 Skill：只有 passed
        String raw = """
                {"passed":true,"issues":["小问题"],"summary":"旧契约"}""";

        Map<String, Object> verdict = SkillOutputAdapter.toReviewVerdict(raw);

        assertEquals(Boolean.TRUE, verdict.get("passed"));
    }

    @Test
    void overallPassedFalseIsNotTurnedIntoTrueness() {
        // 方向性错误最危险：未通过绝不能被适配成通过
        String raw = """
                {"overallPassed":false,"issues":[{"id":"I-1","severity":"Blocker"}],"summary":"有阻断"}""";

        Map<String, Object> verdict = SkillOutputAdapter.toReviewVerdict(raw);

        assertEquals(Boolean.FALSE, verdict.get("passed"));
    }

    @Test
    void issuesAreKeptAndObjectItemsSummarized() {
        // SKILL 的 issues 是对象数组，平台下游把它当自由结构存，适配层只保证不丢
        String raw = """
                {"overallPassed":false,
                 "issues":[{"id":"I-1","severity":"Blocker","fileName":"a.java","recommendation":"补空值校验"}],
                 "summary":"有阻断"}""";

        Map<String, Object> verdict = SkillOutputAdapter.toReviewVerdict(raw);

        Object issues = verdict.get("issues");
        assertNotNull(issues, "issues 不能丢（排查全靠它）");
        assertTrue(issues instanceof List<?>, "issues 应保持数组形态");
        assertEquals(1, ((List<?>) issues).size());
    }

    @Test
    void summaryIsPreserved() {
        Map<String, Object> verdict = SkillOutputAdapter.toReviewVerdict(SKILL_OUTPUT);

        assertEquals("实现完整，无阻断问题", verdict.get("summary"));
    }

    @Test
    void returnsNullWhenOutputNotParsable() {
        assertNull(SkillOutputAdapter.toReviewVerdict("这不是 JSON"));
        assertNull(SkillOutputAdapter.toReviewVerdict(""));
    }

    @Test
    void returnsNullWhenNeitherPassedFieldPresent() {
        // 两个通过字段都没有 → 不可用，交给调用方 fail-closed（不能默认当通过）
        Map<String, Object> verdict = SkillOutputAdapter.toReviewVerdict(
                "{\"summary\":\"没有结论字段\",\"issues\":[]}");

        assertNull(verdict, "没有结论字段时必须返回 null，让调用方 fail-closed");
    }

    @Test
    void falseIsNotConfusedWithMissing() {
        // 防呆：false 是有效结论，不能因为 Boolean.FALSE 的"假值"被当成缺失
        Map<String, Object> verdict = SkillOutputAdapter.toReviewVerdict("{\"passed\":false}");

        assertNotNull(verdict);
        assertFalse((Boolean) verdict.get("passed"));
    }
}
