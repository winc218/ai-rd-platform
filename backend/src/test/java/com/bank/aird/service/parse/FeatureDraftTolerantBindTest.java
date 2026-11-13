package com.bank.aird.service.parse;

import com.bank.aird.ai.model.FeatureDraft;
import com.bank.aird.config.AiParseConfig;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * ④ 特性故事：<b>两个 mapper 口径不一致</b>留下的口子。
 *
 * <p>本 commit 之前只改了 {@code ResilientJsonParser} 的 mapper（它管 L1 判定），
 * 但 {@code AiStructuredOutputService.bind()/bindList()} 用的是另一个实例，仍然开着
 * {@code FAIL_ON_UNKNOWN_PROPERTIES}。于是会出现一种自相矛盾的组合：
 * 解析链说「L1 直接解析成立」，绑定却抛 {@code UnrecognizedPropertyException} 被吞成 null
 * → {@code value == null} → L5 → 502。</p>
 *
 * <p>④ 属于 {@code AiStagePolicy.REAL_STAGES}，是真实跑的阶段；它的平台 schema 是扁平数组，
 * {@code SkillOutputAdapter.toFeatureDrafts} 对数组直接返回 null 交给调用方，所以必走这条
 * 解析链——这个口子是真会踩到的。</p>
 */
class FeatureDraftTolerantBindTest {

    private final AiStructuredOutputService service = serviceWithDefaults();

    private static AiStructuredOutputService serviceWithDefaults() {
        // recordQuality 关掉：这组用例只验「绑定是否成立」，不需要写质量留痕（否则要起库）。
        MockEnvironment env = new MockEnvironment();
        env.setProperty("app.ai.parse.record-quality", "false");
        AiParseConfig cfg = new AiParseConfig(env);
        return new AiStructuredOutputService(new ResilientJsonParser(cfg),
                new ParseQualityRecorder(null, cfg, new com.bank.aird.common.IdGenerator()),
                new AiPromptEnhancer(), cfg);
    }

    @Test
    void featureDraftWithExtraKeyStillBinds() {
        // 平台 schema 之外的键（模型常顺手多给 priority/acceptanceCriteria 之类）
        String json = """
                [{"name":"转账通知","description":"覆盖成功与失败","priority":1,
                  "stories":[{"title":"成功通知","description":"转账成功发通知","acs":["1 秒内收到"],
                              "storyPoint":3,"taskTemplateId":1,"priority":2,
                              "extraNote":"模型多给的键"}]}]""";

        var parsed = service.parseStageList(AiStructuredOutputService.STAGE_FEATURE_STORY, 1L,
                "deepseek-flash", json, FeatureDraft.class, false);

        assertNotNull(parsed.value(),
                "④ 在 REAL_STAGES 里，多一个未知键不该让整个特性故事阶段 502");
        assertNotNull(parsed.value().get(0).stories());
        assertNotNull(parsed.value().get(0).stories().get(0).title());
    }
}
