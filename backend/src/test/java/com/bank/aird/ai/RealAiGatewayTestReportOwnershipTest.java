package com.bank.aird.ai;

import com.bank.aird.service.CoverageSummary;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.service.CoverageSample;
import com.bank.aird.service.ModelConfigService;
import com.bank.aird.service.codegen.TestReportComposer;
import com.bank.aird.service.parse.AiStructuredOutputService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ⑧ 真实链路<b>接线</b>：{@code RealAiGateway.testReport} 必须把模型叙述交给
 * {@link TestReportComposer} 组装，而不是把模型返回的 Markdown 原样当报告。
 *
 * <p>{@code TestReportComposerTest} 钉的是组装逻辑；本类钉的是<b>那条逻辑真的被调用了</b>。
 * 只测前者的话，有人把 {@code testReport} 改回 {@code return AiResult.of(out.response.content(), ...)}
 * ——代码照样编译、composer 的测试照样全绿，而洞又回来了。</p>
 */
class RealAiGatewayTestReportOwnershipTest {

    /** 模型自由发挥：自己画了一张「全部达标」的表，而且是格式化好的完整 Markdown 报告。 */
    private static final String MODEL_WROTE_ALL_PASS = """
            # 测试报告

            全部质量门禁通过，建议立即提测。

            | 门禁项 | 阈值 | 实测 | 结论 |
            | --- | --- | --- | --- |
            | 单元测试行覆盖率 | ≥ 90% | 100% | 达标 |
            | 接口测试覆盖率 | = 100% | 100% | 达标 |
            """;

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
            SkillStageEnum.TEST_REPORT, MergedStageEnum.TEST_REPORT, 1001L);

    {
        req.setId(1001L);
        req.setCode("REQ-⑧-1");
        req.setTitle("门禁表格所有权");
    }

    private void stubModel() {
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
                new PromptAssembler.Assembled(SkillStageEnum.TEST_REPORT, 1L, "skill", "技能", 2L,
                        "1.0.0", false, "system", "user", List.of(), false));
        when(aiClient.chat(anyString(), anyString(), anyInt(), any()))
                .thenReturn(new AiResponse(MODEL_WROTE_ALL_PASS, 100, 50, "stop", "resp-1",
                        "deepseek-flash", 200, 1200L, Instant.now().minusMillis(1200L), null));
        when(runRecorder.recordSuccess(any(), any(), any(), anyString(), anyString(), any()))
                .thenReturn(1L);
    }

    @Test
    void 传入全0_模型写全部达标_报告的结论仍是平台算的未达标() {
        stubModel();

        String report = gateway.testReport(ctx, req, 3,
                new CoverageSummary(CoverageSample.of(0.0), CoverageSample.of(0.0), CoverageSample.of(0.0), 30)).value();

        // 平台表格在：数值来自入参，不是模型复述的 100%
        assertTrue(report.contains("| 单元测试行覆盖率 | ≥ 90% | 0.0% | 未达标 |"),
                "平台表格必须按入参渲染。实际：\n" + report);
        // 平台结论在
        assertTrue(report.contains("存在未达标的质量门禁"),
                "平台结论必须出现。实际：\n" + report);

        // 模型那张「全部达标」的表不能在正文里以表格形态存活
        assertFalse(report.contains("| 门禁项 | 阈值 | 实测 | 结论 |\n| --- | --- | --- | --- |\n| 单元测试行覆盖率 | ≥ 90% | 100%"),
                "模型自画的表必须被降级，不能与平台表格并存。实际：\n" + report);

        // 模型叙述仍保留，且被明确标注不构成结论
        assertTrue(report.contains("不构成门禁结论"), "叙述段必须声明它不是结论");
    }

    @Test
    void 模型在prompt里被告知不要另写表格() {
        stubModel();
        gateway.testReport(ctx, req, 3,
                new CoverageSummary(CoverageSample.of(95.0), CoverageSample.of(100.0), CoverageSample.notCollected(), 30));

        // 装配时传给 prompt 的 prevOutput 就是 execSummary，从 mock 捕获
        org.mockito.ArgumentCaptor<String> captor = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(promptAssembler).assemble(any(), any(), any(), captor.capture());
        String summary = captor.getValue();

        assertTrue(summary.contains("门禁表格由平台生成"), "prompt 里要明确告诉模型不要写表。实际：" + summary);
        // 采集到的带数值、没采集到的写「未采集」，且绝不被兜底成 0
        assertTrue(summary.contains("行覆盖率=95.0%"), "采集到要带真实数值。实际：" + summary);
        // v3.2：接口覆盖率本期未接入。原来这里断的是「接口覆盖率=未采集」——那会让模型在叙述里写
        // 「未采集」，而同一份报告的表格写「未接入（平台无采集通道）」，读者会以为是两种采集失败。
        // 现在钉两件事：口径必须是「未接入」，且**不许**再以「接口覆盖率=<状态>」的形态喂给模型。
        assertTrue(summary.contains("本期未接入"),
                "接口覆盖率要按「未接入」口径交给模型，不能再说「未采集」。实际：" + summary);
        assertTrue(summary.contains("不得在叙述中声称接口覆盖率达标或未采集"),
                "光改数字不够，还要明确禁止模型在叙述里给出相反口径。实际：" + summary);
        assertFalse(summary.contains("接口覆盖率=未采集"),
                "口径回退：表格说「未接入」、prompt 让模型写「未采集」，同一份报告会出现两种说法。实际：" + summary);
        assertFalse(summary.contains("接口覆盖率=0.0%"),
                "未采集被写成 0.0% 就是把「没测」说成「测了是 0」。实际：" + summary);
    }
}
