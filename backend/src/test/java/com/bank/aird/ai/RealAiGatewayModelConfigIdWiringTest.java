package com.bank.aird.ai;

import com.bank.aird.ai.model.ReviewOutput;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.DecisionEnum;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.service.ModelConfigService;
import com.bank.aird.service.codegen.TestReportComposer;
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
 * <b>网关侧接线</b>：每一次真实调用都要把「用的是哪条配置」交到留痕元数据上。
 *
 * <p>与 {@code ModelConfigIdPersistedTest} 的分工：那边验「值能不能进库」，这里验
 * 「值有没有被网关交出来」。两条缺一条都不算接上——只改记录器不传值，落库仍是 null；
 * 只传值不改记录器，值走到门口进不去列。</p>
 *
 * <p><b>三条断言，两条是失败路径</b>，理由：</p>
 * <ul>
 *   <li>{@code successTraceCarriesConfigId}：成功路径必须带；</li>
 *   <li>{@code parseFailureTraceCarriesConfigId}：<b>HTTP 成功但解析失败</b>（
 *       {@link AiOutputInvalidException}）。这条走的是 {@code out.meta(null)}，
 *       只接成功路径时它会红——它才是「两路都接」的证据；</li>
 *   <li>{@code httpFailureTraceCarriesConfigId}：<b>HTTP 本身失败</b>
 *       （{@link AiUnavailableException}）。这条走 {@code invoke()} 的两个 catch，
 *       那里没有 {@code CallOutcome}（没有响应），{@code cfg} 却在作用域内——
 *       如果实现只改 {@code CallOutcome.meta()}，这条必红。</li>
 * </ul>
 *
 * <p>另外断言返回给调用方的 {@code AiResult.meta()} 也带着配置 id：④ 的
 * {@code withReview()} 会重建一次 {@code AiRunMeta}，漏传一次就静默丢掉。</p>
 */
class RealAiGatewayModelConfigIdWiringTest {

    private static final long CONFIG_ID = 9001L;

    private final AiClient aiClient = mock(AiClient.class);
    private final AiModeService modeService = mock(AiModeService.class);
    private final ModelConfigService modelConfigService = mock(ModelConfigService.class);
    private final PromptAssembler promptAssembler = mock(PromptAssembler.class);
    private final AiStructuredOutputService structuredOutput = mock(AiStructuredOutputService.class);
    private final AiRunRecorder runRecorder = mock(AiRunRecorder.class);

    private final RealAiGateway gateway = new RealAiGateway(aiClient, modeService, modelConfigService,
            new AiRetryPolicyFactory(), promptAssembler, structuredOutput, runRecorder,
            new TestReportComposer());

    private final Requirement req = new Requirement();
    private final AiCallContext ctx = AiCallContext.of(
            SkillStageEnum.REQUIREMENT_REVIEW, MergedStageEnum.REQUIREMENT_REVIEW, 1001L);

    {
        req.setId(1001L);
        req.setContentText("实现一个批量转账结果通知功能");
    }

    /** 一次真实配置（id=9001）的调用环境；HTTP 层由各用例自己决定成功还是抛。 */
    private void stubConfig() {
        ModelConfig cfg = new ModelConfig();
        cfg.setId(CONFIG_ID);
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
                new PromptAssembler.Assembled(SkillStageEnum.REQUIREMENT_REVIEW, 1L, "skill", "技能", 2L,
                        "1.0.0", false, "system", "user", List.of(), false));
    }

    private AiResponse response(String content) {
        return new AiResponse(content, 100, 50, "stop", "resp-1", "deepseek-flash", 200,
                1200L, Instant.now().minusMillis(1200L), null);
    }

    private void stubHttpSuccess(String content) {
        when(aiClient.chat(anyString(), anyString(), anyInt(), any())).thenReturn(response(content));
    }

    @Test
    @DisplayName("成功留痕的元数据必须带本次真实使用的配置 id（返回给调用方的 meta 也要带）")
    void successTraceCarriesConfigId() {
        stubConfig();
        stubHttpSuccess("{}");
        ReviewOutput ok = new ReviewOutput(new BigDecimal("88"), DecisionEnum.READY, 0, 0,
                List.of(), List.of(), List.of(), "ok", List.of(), List.of());
        doReturn(new AiStructuredOutputService.StageParseResult<>(
                ok, "{}", 1, false, false, false, 5L)).when(structuredOutput).parseStage(
                eq(AiStructuredOutputService.STAGE_REQ_REVIEW), any(), anyString(), anyString(),
                any(), any(), anyBoolean());

        AiResult<ReviewOutput> result = gateway.review(ctx, req);

        ArgumentCaptor<AiRunMeta> captor = ArgumentCaptor.forClass(AiRunMeta.class);
        verify(runRecorder, times(1)).recordSuccess(any(), any(), captor.capture(), anyString(),
                anyString(), any());
        assertEquals(Long.valueOf(CONFIG_ID), captor.getValue().modelConfigId(),
                "真实调用成功，却交出一个不知道用了哪条配置的元数据");

        assertNotNull(result.meta(), "④ 会经 withReview 重建 meta，那条路径也不能把配置 id 丢掉");
        assertEquals(Long.valueOf(CONFIG_ID), result.meta().modelConfigId(),
                "返回给调用方的 meta 丢了配置 id");
    }

    @Test
    @DisplayName("解析失败留痕也要带配置 id —— 只接成功路径时这条会红")
    void parseFailureTraceCarriesConfigId() {
        stubConfig();
        stubHttpSuccess("{}");
        // 典型 L4 残缺绑定：分数有值、decision 为 null
        ReviewOutput halfBaked = new ReviewOutput(new BigDecimal("78"), null, 0, 0,
                List.of(), List.of(), List.of(), null, List.of(), List.of());
        doReturn(new AiStructuredOutputService.StageParseResult<>(
                halfBaked, "{}", 4, true, true, false, 5L)).when(structuredOutput).parseStage(
                eq(AiStructuredOutputService.STAGE_REQ_REVIEW), any(), anyString(), anyString(),
                any(), any(), anyBoolean());

        assertThrows(AiOutputInvalidException.class, () -> gateway.review(ctx, req));

        ArgumentCaptor<AiRunMeta> captor = ArgumentCaptor.forClass(AiRunMeta.class);
        verify(runRecorder, times(1)).recordFailure(any(), any(),
                eq(AiErrorCode.AI_OUTPUT_INVALID), anyString(), anyLong(), any(),
                captor.capture(), eq(4));
        assertEquals(Long.valueOf(CONFIG_ID), captor.getValue().modelConfigId(),
                "上游真的被调用过、真的花了钱，失败行却不知道用的是哪条配置");
        verify(runRecorder, never()).recordSuccess(any(), any(), any(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("HTTP 本身失败时也要带配置 id —— 这一档没有响应，只有 invoke() 作用域里的 cfg")
    void httpFailureTraceCarriesConfigId() {
        stubConfig();
        when(aiClient.chat(anyString(), anyString(), anyInt(), any()))
                .thenThrow(new AiUnavailableException(AiErrorCode.AI_CONNECT, "连接失败", true));

        assertThrows(AiUnavailableException.class, () -> gateway.review(ctx, req));

        ArgumentCaptor<AiRunMeta> captor = ArgumentCaptor.forClass(AiRunMeta.class);
        verify(runRecorder, times(1)).recordFailure(any(), any(), eq(AiErrorCode.AI_CONNECT),
                anyString(), anyLong(), any(), captor.capture());
        assertNotNull(captor.getValue(), "HTTP 失败时没有响应，但配置是知道的");
        assertEquals(Long.valueOf(CONFIG_ID), captor.getValue().modelConfigId(),
                "cfg 就在 catch 的作用域里，却没把它交出去");
    }
}
