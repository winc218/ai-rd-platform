package com.bank.aird.service.parse;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.AiParseConfig;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 解析链接入门面（T11）：修复重试（错误回喂、按阶段可配 #22=C）+ 列表解析 + Prompt 强化。
 */
class AiStructuredOutputRetryTest {

    record Story(String id, String title, int point) {
    }

    private AiStructuredOutputService service(AiParseConfig cfg) {
        ResilientJsonParser parser = new ResilientJsonParser(cfg);
        // requirementId 传 null → 质量记录短路（不触库），专注验证解析/重试逻辑
        ParseQualityRecorder recorder = new ParseQualityRecorder(null, cfg, new IdGenerator());
        return new AiStructuredOutputService(parser, recorder, new AiPromptEnhancer(), cfg);
    }

    @Test
    void retryFeedsErrorAndRecovers() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("app.ai.parse.max-retries.review", "3");
        AiStructuredOutputService svc = service(new AiParseConfig(env));

        AtomicInteger calls = new AtomicInteger();
        AiReinvoker reinvoker = (err, attempt) -> {
            calls.incrementAndGet();
            return "{\"id\":\"R1\",\"title\":\"修正后\",\"point\":2}";
        };
        AiStructuredOutputService.StageParseResult<Story> result = svc.parseStage(
                AiStructuredOutputService.STAGE_REQ_REVIEW, null, "mock",
                "本次未按 Schema 输出", Story.class, reinvoker);

        assertEquals(ResilientJsonParser.LEVEL_DIRECT, result.level(), "重试后命中 L1");
        assertTrue(result.retried());
        assertEquals(1, calls.get());
        assertNotNull(result.value());
        assertEquals("R1", result.value().id());
    }

    @Test
    void retryExhaustsThenFlagsHumanConfirm() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("app.ai.parse.max-retries.review", "2");
        AiStructuredOutputService svc = service(new AiParseConfig(env));

        AtomicInteger calls = new AtomicInteger();
        AiReinvoker alwaysBad = (err, attempt) -> {
            calls.incrementAndGet();
            return "仍不是 JSON";
        };
        AiStructuredOutputService.StageParseResult<Story> result = svc.parseStage(
                AiStructuredOutputService.STAGE_REQ_REVIEW, null, "mock",
                "非法输出", Story.class, alwaysBad);

        assertEquals(2, calls.get(), "重试上限 = app.ai.parse.max-retries.review = 2");
        assertEquals(ResilientJsonParser.LEVEL_UNRESOLVED, result.level());
        assertTrue(result.retried());
        assertTrue(result.needsHumanConfirm(), "重试仍失败 → 转人工校验");
        assertNull(result.value());
    }

    @Test
    void parseStageListBindsArray() {
        AiStructuredOutputService svc = service(new AiParseConfig(new MockEnvironment()));
        AiStructuredOutputService.StageParseResult<List<Story>> result = svc.parseStageList(
                AiStructuredOutputService.STAGE_FEATURE_STORY, null, "mock",
                "[{\"id\":\"A\",\"title\":\"t\",\"point\":1}]", Story.class);
        assertNotNull(result.value());
        assertEquals(1, result.value().size());
        assertEquals("A", result.value().get(0).id());
    }

    @Test
    void promptEnhancerEnforcesContract() {
        AiPromptEnhancer enhancer = new AiPromptEnhancer();
        String prompt = enhancer.enhance("生成用户故事", "{\"type\":\"object\"}", List.of("输入1 → 输出1"));
        assertTrue(prompt.contains(AiPromptEnhancer.OPEN_MARKER));
        assertTrue(prompt.contains(AiPromptEnhancer.CLOSE_MARKER));
        assertTrue(prompt.contains("禁止"), "含禁止项");
        assertTrue(prompt.contains("JSON Schema"));
        assertTrue(prompt.contains("示例"));
    }

    @Test
    void stageKeyMapsToConfigSuffix() {
        AiStructuredOutputService svc = service(new AiParseConfig(new MockEnvironment()));
        assertEquals("review", svc.stageKey(AiStructuredOutputService.STAGE_REQ_REVIEW));
        assertEquals("feature-story", svc.stageKey(AiStructuredOutputService.STAGE_FEATURE_STORY));
        assertEquals("api-case", svc.stageKey(AiStructuredOutputService.STAGE_API_CASE));
    }
}
