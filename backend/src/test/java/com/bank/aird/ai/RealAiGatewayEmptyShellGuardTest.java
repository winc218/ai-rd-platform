package com.bank.aird.ai;

import com.bank.aird.ai.model.FeatureDraft;
import com.bank.aird.ai.model.SpecReviewDraft;
import com.bank.aird.ai.model.StoryDraft;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.service.ModelConfigService;
import com.bank.aird.service.parse.AiStructuredOutputService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * <b>③④ 的「空壳放行」缺口</b>：无关 JSON 也能绑出一个非 null 的真对象，然后当成功入库。
 *
 * <p><b>缺陷本身</b>：① 在 {@code review()} 里有 {@code decision == null} 的单条门禁，③④ 没有同构的。</p>
 * <ul>
 *   <li>{@link com.bank.aird.ai.model.SpecReviewDraftDeserializer} 只要 {@code root} 是 JSON 对象就
 *       {@code return new SpecReviewDraft(...)}，<b>不校验任何字段</b>——
 *       喂 {@code {"foo":"bar"}} 得到的是 {@code score=null / decision=null / issues=[] / summary=null}
 *       的真对象，{@code requireParsedRecorded} 只看 {@code value != null}，于是放行并 {@code recordSuccess}。</li>
 *   <li>④ 的 {@code SkillOutputAdapter.toFeatureDrafts} 有守卫（数组 / 两个数组键都没有 → null），
 *       但适配失败后会回落到严格解析链 {@code FeatureDraft[]} 绑定；若模型给出 {@code [{}]}、{@code [{"x":1}]}
 *       这类数组，绑出来是「name 为 null、stories 为空」的真元素，同样非 null 放行。</li>
 * </ul>
 *
 * <p><b>为什么必须拦</b>：这不是「模型说没过」，是<b>我们没接住</b>。放行的后果是页面上出现
 * 一条「成功」的预评审——零问题、零结论、有执行记录，用户读成「AI 看过了，没问题」。
 * ① 那次事故（78 分 / 决策灰色『-』/ P0 未闭环 0，被读成「78 分零问题」，还把 p0Open=0 写进了
 * {@code requirement.p0Unclosed}）就是同一类病的另一种形状。</p>
 *
 * <p><b>判据为什么这么定</b>：</p>
 * <ul>
 *   <li>③ 不能只判 {@code decision == null}——那会漏掉「decision 蒙对了、内容全空」的情况；
 *       但也不能要求 {@code score} 必有，SKILL 里它是可选提示。故取
 *       「{@code decision == null} <b>或</b>（{@code score == null} 且 {@code issues} 空 且 {@code summary == null}）」。</li>
 *   <li>④ 只判「元素<b>全部</b> {@code name} 与 {@code stories} 都为空」。合法的
 *       「只有 feature 没有 story」是 {@code stories} 空但 {@code name} 有值，<b>必须放行</b>——
 *       门禁开太狠会把正常输出也判死，那比不拦更糟。</li>
 * </ul>
 */
class RealAiGatewayEmptyShellGuardTest {

    private final AiClient aiClient = mock(AiClient.class);
    private final AiModeService modeService = mock(AiModeService.class);
    private final ModelConfigService modelConfigService = mock(ModelConfigService.class);
    private final PromptAssembler promptAssembler = mock(PromptAssembler.class);
    private final AiStructuredOutputService structuredOutput = mock(AiStructuredOutputService.class);
    private final AiRunRecorder runRecorder = mock(AiRunRecorder.class);

    private final RealAiGateway gateway = new RealAiGateway(aiClient, modeService, modelConfigService,
            new AiRetryPolicyFactory(), promptAssembler, structuredOutput, runRecorder,
            new com.bank.aird.service.codegen.TestReportComposer());

    private final Requirement req = new Requirement();
    private final AiCallContext ctx = AiCallContext.of(
            SkillStageEnum.REQUIREMENT_REVIEW, MergedStageEnum.REQUIREMENT_REVIEW, 1001L);

    {
        req.setId(1001L);
        req.setContentText("实现一个批量转账结果通知功能");
    }

    private void stubCall(String content, SkillStageEnum stage) {
        ModelConfig cfg = new ModelConfig();
        cfg.setId(9001L);
        cfg.setBaseUrl("https://api.deepseek.com");
        cfg.setModel("deepseek-flash");
        cfg.setApiKeyEnc("enc-key");
        cfg.setTimeout(300);
        cfg.setMaxRetries(0);
        cfg.setTemperature(new BigDecimal("0.3"));
        cfg.setSupportsJsonSchema(false);
        cfg.setDefaultFlag(true);
        cfg.setActive(true);

        when(modeService.decide()).thenReturn(new AiModeService.Decision(AiMode.REAL, "测试", cfg, false));
        when(modeService.current()).thenReturn(AiMode.REAL);
        when(modelConfigService.decryptApiKey("enc-key")).thenReturn("sk-test-0000");
        when(promptAssembler.assemble(any(), any(), any(), any())).thenReturn(
                new PromptAssembler.Assembled(stage, 1L, "skill", "技能", 2L,
                        "1.0.0", false, "system", "user", List.of(), false));
        when(aiClient.chat(anyString(), anyString(), anyInt(), any())).thenReturn(
                new AiResponse(content, 100, 50, "stop", "resp-1", "deepseek-flash", 200,
                        1200L, Instant.now().minusMillis(1200L), null));
        when(runRecorder.recordSuccess(any(), any(), any(), anyString(), anyString(), any())).thenReturn(1L);
    }

    @SuppressWarnings("unchecked")
    private void stubParsed(SkillStageEnum stage, Object value, int level) {
        // 注意：Gateway 传给 parseStage 的不是 SkillStageEnum.name()——
        // ④ 的枚举名是 FEATURE_STORY_GENERATE，而解析链的阶段键是 "FEATURE_STORY"。
        // 这里必须按解析链的键 stub，否则 mock 返回 null，测出来的是桩没打上而不是门禁缺失。
        String parseKey = switch (stage) {
            case REQUIREMENT_REVIEW -> AiStructuredOutputService.STAGE_REQ_REVIEW;
            case SPEC_REVIEW -> AiStructuredOutputService.STAGE_SPEC_REVIEW;
            case FEATURE_STORY_GENERATE -> AiStructuredOutputService.STAGE_FEATURE_STORY;
            default -> stage.name();
        };
        doReturn(new AiStructuredOutputService.StageParseResult(value, "{}", level, false, false, false, 5L))
                .when(structuredOutput).parseStage(eq(parseKey), any(), anyString(), anyString(),
                        any(), any(), anyBoolean());
    }

    /** 失败留痕的文案里必须能看出是「输出不是这个结构」，而不是「模型判定没通过」。 */
    private void assertTraceBlamesStructure() {
        ArgumentCaptor<String> msg = ArgumentCaptor.forClass(String.class);
        // 解析链给出了级别（本文件的桩全是 L1），留痕必须带上——
        // 否则页面上「需人工确认 · L1」的后缀永远不出现。
        verify(runRecorder, atLeastOnce()).recordFailure(any(), any(), eq(AiErrorCode.AI_OUTPUT_INVALID),
                msg.capture(), anyLong(), any(), any(), eq(1));
        String text = msg.getValue();
        assertTrue(text.contains("结构") || text.contains("内容"),
                "留痕要说清是「输出不是这个结构」（我们的解析没接住），而不是让用户以为模型判定没过：" + text);
    }

    // ---------- ③ 需规预评审 ----------

    @Test
    @DisplayName("③ 无关 JSON 绑出的空壳（decision/score/summary 全空、issues 空）必须 fail-closed")
    void specReviewEmptyShellFailsClosed() {
        stubCall("{\"foo\":\"bar\"}", SkillStageEnum.SPEC_REVIEW);
        // deserializer 对任何 JSON 对象都会返回非 null 的真实例——这正是缺口
        stubParsed(SkillStageEnum.SPEC_REVIEW, new SpecReviewDraft(null, null, List.of(), List.of(), null), 1);

        assertThrows(AiOutputInvalidException.class, () -> gateway.specReview(ctx, req, null),
                "空壳非 null 就放行，页面上会变成「AI 预评审通过、零问题」");

        assertTraceBlamesStructure();
        verify(runRecorder, never()).recordSuccess(any(), any(), any(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("③ decision 蒙对但内容全空，同样要拦（只判 decision==null 会漏掉这种）")
    void specReviewDecisionOnlyShellStillFailsClosed() {
        stubCall("{\"decision\":\"PASS\"}", SkillStageEnum.SPEC_REVIEW);
        stubParsed(SkillStageEnum.SPEC_REVIEW,
                new SpecReviewDraft(null, "PASS", List.of(), List.of(), null), 1);

        assertThrows(AiOutputInvalidException.class, () -> gateway.specReview(ctx, req, null));
        verify(runRecorder, never()).recordSuccess(any(), any(), any(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("③ 只有 summary、没有 decision，仍要拦（decision 是结论字段）")
    void specReviewWithoutDecisionFailsClosed() {
        stubCall("{\"summary\":\"看起来还行\"}", SkillStageEnum.SPEC_REVIEW);
        stubParsed(SkillStageEnum.SPEC_REVIEW,
                new SpecReviewDraft(null, null, List.of(), List.of(), "看起来还行"), 1);

        assertThrows(AiOutputInvalidException.class, () -> gateway.specReview(ctx, req, null));
    }

    @Test
    @DisplayName("③ 正常预评审（有 conclusion 与问题清单）必须放行，门禁不能误伤")
    void specReviewWithRealContentPasses() {
        stubCall("{\"decision\":\"CONDITIONAL_PASS\",\"score\":72,\"issues\":[\"[Major][完整性] 缺超时\"]}",
                SkillStageEnum.SPEC_REVIEW);
        SpecReviewDraft ok = new SpecReviewDraft("72", "CONDITIONAL_PASS",
                List.of("[Major][完整性] 缺超时"), List.of("补充超时"), null);
        stubParsed(SkillStageEnum.SPEC_REVIEW, ok, 1);

        var result = gateway.specReview(ctx, req, null);

        assertNotNull(result);
        assertEquals("CONDITIONAL_PASS", result.value().decision());
        // 7 参重载（级别未知的那批调用点）也没被调用，才算「一条失败留痕都没有」
        verify(runRecorder, never()).recordFailure(any(), any(), any(), anyString(), anyLong(), any(), any());
        verify(runRecorder, never()).recordFailure(any(), any(), any(), anyString(), anyLong(), any(), any(), any());
    }

    // ---------- ④ 特性与用户故事 ----------

    @Test
    @DisplayName("④ 严格链绑出「name 空、stories 空」的元素时必须 fail-closed")
    void featureStoriesEmptyShellFailsClosed() {
        // 适配器对数组直接返回 null 交给调用方，所以这份输入必然落到严格绑定链
        stubCall("[{}]", SkillStageEnum.FEATURE_STORY_GENERATE);
        stubParsed(SkillStageEnum.FEATURE_STORY_GENERATE,
                new FeatureDraft[]{new FeatureDraft(null, null, List.of())}, 1);

        assertThrows(AiOutputInvalidException.class, () -> gateway.featureStories(ctx, req),
                "一个 name 都没有的数组不是特性故事，放行等于把「模型没照格式答」记成成功");

        assertTraceBlamesStructure();
        verify(runRecorder, never()).recordSuccess(any(), any(), any(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("④ 多个元素全都空同样拦（不能因为「有一条像样」就整体放行）")
    void featureStoriesAllEmptyElementsFailClosed() {
        stubCall("[{\"x\":1},{\"y\":2}]", SkillStageEnum.FEATURE_STORY_GENERATE);
        stubParsed(SkillStageEnum.FEATURE_STORY_GENERATE,
                new FeatureDraft[]{new FeatureDraft(null, "描述", List.of()),
                        new FeatureDraft("", null, List.of())}, 1);

        assertThrows(AiOutputInvalidException.class, () -> gateway.featureStories(ctx, req));
    }

    @Test
    @DisplayName("④ 只有特性没有故事必须放行——门禁开太狠会把正常输出判死")
    void featureWithoutStoriesStillPasses() {
        stubCall("[{\"name\":\"转账通知\",\"description\":\"覆盖成功与失败\",\"stories\":[]}]",
                SkillStageEnum.FEATURE_STORY_GENERATE);
        stubParsed(SkillStageEnum.FEATURE_STORY_GENERATE,
                new FeatureDraft[]{new FeatureDraft("转账通知", "覆盖成功与失败", List.of())}, 1);

        var result = gateway.featureStories(ctx, req);

        assertNotNull(result);
        assertEquals(1, result.value().size());
        assertEquals("转账通知", result.value().get(0).name());
        // 7 参重载（级别未知的那批调用点）也没被调用，才算「一条失败留痕都没有」
        verify(runRecorder, never()).recordFailure(any(), any(), any(), anyString(), anyLong(), any(), any());
        verify(runRecorder, never()).recordFailure(any(), any(), any(), anyString(), anyLong(), any(), any(), any());
    }

    @Test
    @DisplayName("④ 只有一个空元素、其余有内容时必须放行（判据是「全部为空」而不是「存在空」）")
    void featureStoriesPartiallyFilledPasses() {
        stubCall("[{\"name\":\"转账通知\",\"stories\":[{\"title\":\"成功通知\"}]}]",
                SkillStageEnum.FEATURE_STORY_GENERATE);
        stubParsed(SkillStageEnum.FEATURE_STORY_GENERATE,
                new FeatureDraft[]{new FeatureDraft(null, null, List.of()),
                        new FeatureDraft("转账通知", null,
                                List.of(new StoryDraft("成功通知", null, List.of(), 1, 1, 3)))}, 1);

        var result = gateway.featureStories(ctx, req);

        assertEquals(2, result.value().size(), "只要有一条真有内容就不是空壳，不能整体判死");
    }

    @Test
    @DisplayName("④ 元素 name 空但有 stories 也算有内容，放行")
    void featureWithOnlyStoriesPasses() {
        stubCall("[{\"stories\":[{\"title\":\"成功通知\"}]}]", SkillStageEnum.FEATURE_STORY_GENERATE);
        stubParsed(SkillStageEnum.FEATURE_STORY_GENERATE,
                new FeatureDraft[]{new FeatureDraft(null, null,
                        List.of(new StoryDraft("成功通知", null, List.of(), 1, 1, 3)))}, 1);

        assertEquals(1, gateway.featureStories(ctx, req).value().size());
    }
}
