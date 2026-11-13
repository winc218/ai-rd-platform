package com.bank.aird.ai;

import com.bank.aird.ai.model.ReviewOutput;
import com.bank.aird.ai.model.SpecReviewDraft;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.DecisionEnum;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.service.ModelConfigService;
import com.bank.aird.service.parse.AiStructuredOutputService;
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
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * <b>「调用成功、解析失败」必须留痕</b>（v1.2 实机缺陷回归）。
 *
 * <p><b>真实缺陷</b>：真实 AI ① 需求评审调用跑通、但解析链只到 L4/L5 时，{@code RealAiGateway}
 * 抛 {@link AiOutputInvalidException}（→ HTTP 502），而
 * {@code GET /api/v1/ai/executions?requirementId=...} 查回来 {@code total=0}——
 * 页面上看起来「这个阶段从没跑过」，事后完全无法排查。日志里有、执行记录里查不到。</p>
 *
 * <p><b>根因</b>：{@code invoke()} 只负责 HTTP 那一段，成功返回后异常是在<b>之后的解析环节</b>
 * 抛出的，而之前只有 ④ 特性故事写了失败留痕，①②③ 没写——同一类失败两种口径。
 * 修复后把「解析失败先留痕再上抛」抽成 {@code requireParsedRecorded} 唯一入口。</p>
 *
 * <p>本类只验「失败是否留痕、异常是否照旧上抛」这两件事实；解析链本身的行为由
 * {@code AiStructuredOutputService} 的用例覆盖，这里全部 mock。</p>
 */
class RealAiGatewayParseFailureTraceTest {

    private final AiClient aiClient = mock(AiClient.class);
    private final AiModeService modeService = mock(AiModeService.class);
    private final ModelConfigService modelConfigService = mock(ModelConfigService.class);
    private final PromptAssembler promptAssembler = mock(PromptAssembler.class);
    private final AiStructuredOutputService structuredOutput = mock(AiStructuredOutputService.class);
    private final AiRunRecorder runRecorder = mock(AiRunRecorder.class);

    private final RealAiGateway gateway = new RealAiGateway(aiClient, modeService, modelConfigService,
            new AiRetryPolicyFactory(), promptAssembler, structuredOutput, runRecorder);

    private final Requirement req = new Requirement();
    private final AiCallContext ctx = AiCallContext.of(
            SkillStageEnum.REQUIREMENT_REVIEW, MergedStageEnum.REQUIREMENT_REVIEW, 1001L);

    {
        req.setId(1001L);
        req.setContentText("实现一个批量转账结果通知功能");
    }

    /** 一次「HTTP 成功但输出不可解析」的调用环境。 */
    private void stubSuccessfulCall(String content, boolean truncated) {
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

        when(modeService.decide()).thenReturn(
                new AiModeService.Decision(AiMode.REAL, "测试", cfg, false));
        when(modeService.current()).thenReturn(AiMode.REAL);
        when(modelConfigService.decryptApiKey("enc-key")).thenReturn("sk-test-0000");
        when(promptAssembler.assemble(any(), any(), any(), any())).thenReturn(
                new PromptAssembler.Assembled(SkillStageEnum.REQUIREMENT_REVIEW, 1L, "skill", "技能", 2L,
                        "1.0.0", false, "system", "user", List.of(), false));
        when(aiClient.chat(anyString(), anyString(), anyInt(), any())).thenReturn(
                new AiResponse(content, 100, 50, truncated ? "length" : "stop", "resp-1",
                        "deepseek-flash", 200, 1200L, Instant.now().minusMillis(1200L), null));
    }

    private AiStructuredOutputService.StageParseResult<Object> unresolved(int level) {
        return new AiStructuredOutputService.StageParseResult<>(
                null, "{}", level, true, true, false, 5L);
    }

    @Test
    void reviewParseFailureWritesFailureTraceThenThrows() {
        stubSuccessfulCall("这不是 JSON", false);
        doReturn(unresolved(4)).when(structuredOutput).parseStage(
                eq(AiStructuredOutputService.STAGE_REQ_REVIEW), any(), anyString(), anyString(),
                any(), any(), anyBoolean());

        assertThrows(AiOutputInvalidException.class, () -> gateway.review(ctx, req));

        // 关键判据：失败留痕必须写且只写一条（旧实现是一条都没有 → total=0）
        ArgumentCaptor<AiRunMeta> metaCaptor = ArgumentCaptor.forClass(AiRunMeta.class);
        verify(runRecorder, times(1)).recordFailure(any(), any(), eq(AiErrorCode.AI_OUTPUT_INVALID),
                anyString(), anyLong(), any(), metaCaptor.capture());
        // v1.2 final15：调用成功才解析失败 → 上游确实花过钱，四列必须落值
        AiRunMeta meta = metaCaptor.getValue();
        assertNotNull(meta, "解析失败时上游已返回响应，meta 不能为 null");
        assertEquals("deepseek-flash", meta.modelName());
        assertEquals(100, meta.promptTokens());
        assertEquals(50, meta.completionTokens());
        assertEquals("stop", meta.finishReason());
        // 失败路径不得写成功留痕（否则页面上会出现「成功」和「失败」两条）
        verify(runRecorder, never()).recordSuccess(any(), any(), any(), anyString(), anyString(), any());
    }

    @Test
    void specReviewParseFailureWritesFailureTraceThenThrows() {
        stubSuccessfulCall("这不是 JSON", false);
        doReturn(unresolved(5)).when(structuredOutput).parseStage(
                eq(AiStructuredOutputService.STAGE_SPEC_REVIEW), any(), anyString(), anyString(),
                any(), any(), anyBoolean());

        assertThrows(AiOutputInvalidException.class, () -> gateway.specReview(ctx, req, null));

        ArgumentCaptor<AiRunMeta> metaCaptor = ArgumentCaptor.forClass(AiRunMeta.class);
        verify(runRecorder, times(1)).recordFailure(any(), any(), eq(AiErrorCode.AI_OUTPUT_INVALID),
                anyString(), anyLong(), any(), metaCaptor.capture());
        assertNotNull(metaCaptor.getValue(), "②同样要带上游已返回的元数据");
    }

    @Test
    void parseSuccessDoesNotWriteFailureTrace() {
        stubSuccessfulCall("{}", false);
        ReviewOutput ok = new ReviewOutput(new BigDecimal("88"), DecisionEnum.READY, 0, 0,
                List.of(), List.of(), List.of(), "ok", List.of(), List.of());
        doReturn(new AiStructuredOutputService.StageParseResult<>(
                ok, "{}", 1, false, false, false, 5L)).when(structuredOutput).parseStage(
                eq(AiStructuredOutputService.STAGE_REQ_REVIEW), any(), anyString(), anyString(),
                any(), any(), anyBoolean());

        gateway.review(ctx, req);

        // 防呆：不能把成功也记成失败（那会让「失败率」指标失真）
        verify(runRecorder, never()).recordFailure(any(), any(), any(), anyString(), anyLong(), any());
    }

    @Test
    void truncatedOutputWritesFailureTraceThenThrows() {
        stubSuccessfulCall("很长的半截文档", true);

        AiOutputInvalidException e = assertThrows(AiOutputInvalidException.class,
                () -> gateway.specMarkdown(ctx, req));

        assertTrue(e.getMessage().contains("截断"), "截断必须给出可操作的提示");
        ArgumentCaptor<AiRunMeta> metaCaptor = ArgumentCaptor.forClass(AiRunMeta.class);
        verify(runRecorder, times(1)).recordFailure(any(), any(), eq(AiErrorCode.AI_OUTPUT_INVALID),
                anyString(), anyLong(), any(), metaCaptor.capture());
        // 截断 = finish_reason=length，这条事实必须进留痕（否则调 max_tokens 时无从判断）
        assertEquals("length", metaCaptor.getValue().finishReason());
    }
}
