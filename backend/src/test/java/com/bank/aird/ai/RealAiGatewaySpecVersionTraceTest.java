package com.bank.aird.ai;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.AiParseConfig;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.entity.SpecDocument;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.service.ModelConfigService;
import com.bank.aird.service.codegen.TestReportComposer;
import com.bank.aird.service.parse.AiPromptEnhancer;
import com.bank.aird.service.parse.AiStructuredOutputService;
import com.bank.aird.service.parse.ParseQualityRecorder;
import com.bank.aird.service.parse.ResilientJsonParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * <b>③ 预评审留痕必须记住「这条意见是针对哪一版需规说的」</b>。
 *
 * <p><b>缺陷</b>：{@code preReview} 只把 {@code specVersion} 放进 <b>HTTP 响应 VO</b>
 * （{@code SpecDocService.java:120}），而落库路径 {@code recordSuccess} 写进
 * {@code exec_result_json} 的键只有 {@code parseLevel / needsHumanConfirm / retried /
 * finishReason}，<b>没有任何版本号</b>。后果是：页面刷新后再从留痕反查这条意见时，
 * 拿到的结论不知道对应 v1 还是 v3；若正文已被 AI 重新生成（v1 → v2），旧意见会被当作
 * 对新正文的评估显示出来 —— 正是产品口径里「绝不能拿旧意见配新正文」那一条。</p>
 *
 * <p><b>为什么零迁移</b>：{@code skill_execution_log.exec_result_json} 是
 * {@code LONGTEXT}（{@code V1__init.sql:358}），本来就是自由 JSON；塞一个键不需要新列、
 * 不需要迁移脚本。{@code spec_version} 这个列名在 28 个迁移脚本里零命中。</p>
 *
 * <p><b>为什么用真解析链</b>（真的 {@link ResilientJsonParser} + 真的
 * {@link AiStructuredOutputService} + 真的 {@link AiRunRecorder}）：断言的是
 * {@code SkillExecutionLogRepository.save} 收到的落库行，也就是真正进
 * {@code exec_result_json} 的那份内容，而不是某个中间变量。</p>
 */
class RealAiGatewaySpecVersionTraceTest {

    /** ③ 的合法输出：decision 有值 + summary 非空，不会触发空壳门禁。 */
    private static final String SPEC_REVIEW_OK = """
            {"score":"78","decision":"CONDITIONAL_PASS",
             "issues":["[P1][接口] 缺少异常分支说明"],
             "suggestions":["补充接口异常场景说明"],
             "summary":"建议补充后复审"}""";

    private final AiClient aiClient = mock(AiClient.class);
    private final AiModeService modeService = mock(AiModeService.class);
    private final ModelConfigService modelConfigService = mock(ModelConfigService.class);
    private final PromptAssembler promptAssembler = mock(PromptAssembler.class);
    private final SkillExecutionLogRepository logRepository = mock(SkillExecutionLogRepository.class);

    private final Requirement req = new Requirement();

    {
        req.setId(1001L);
        req.setContentText("实现一个批量转账结果通知功能");
    }

    /** 真解析链 + 真记录器；只有 HTTP 与数据库是桩。 */
    private RealAiGateway gateway() {
        MockEnvironment env = new MockEnvironment();
        AiParseConfig cfg = new AiParseConfig(env);
        AiStructuredOutputService structuredOutput = new AiStructuredOutputService(
                new ResilientJsonParser(cfg), new ParseQualityRecorder(null, cfg, new IdGenerator()),
                new AiPromptEnhancer(), cfg);
        AiRunRecorder runRecorder = new AiRunRecorder(logRepository, new IdGenerator(), passThroughTx());
        return new RealAiGateway(aiClient, modeService, modelConfigService,
                new AiRetryPolicyFactory(), promptAssembler, structuredOutput, runRecorder,
                new TestReportComposer());
    }

    private AiCallContext ctx() {
        return AiCallContext.of(SkillStageEnum.SPEC_REVIEW, MergedStageEnum.SPEC_REVIEW, 1001L);
    }

    /** 跑一次 ③ 预评审，返回落库的那些行。 */
    private List<SkillExecutionLog> runSpecReview(SpecDocument spec) {
        ModelConfig modelConfig = new ModelConfig();
        modelConfig.setId(9001L);
        modelConfig.setBaseUrl("https://api.deepseek.com");
        modelConfig.setModel("deepseek-flash");
        modelConfig.setApiKeyEnc("enc-key");
        modelConfig.setTimeout(300);
        modelConfig.setMaxRetries(0);
        modelConfig.setTemperature(new BigDecimal("0.3"));
        modelConfig.setSupportsJsonSchema(false);
        modelConfig.setDefaultFlag(true);
        modelConfig.setActive(true);

        when(modeService.decide()).thenReturn(
                new AiModeService.Decision(AiMode.REAL, "测试", modelConfig, false));
        when(modeService.current()).thenReturn(AiMode.REAL);
        when(modelConfigService.decryptApiKey("enc-key")).thenReturn("sk-test-0000");
        when(promptAssembler.assemble(any(), any(), any(), any())).thenReturn(
                new PromptAssembler.Assembled(SkillStageEnum.SPEC_REVIEW, 1L, "skill", "技能", 2L,
                        "1.0.0", false, "system", "user", List.of(), false));
        when(aiClient.chat(anyString(), anyString(), anyInt(), any()))
                .thenReturn(response(SPEC_REVIEW_OK));

        List<SkillExecutionLog> saved = new ArrayList<>();
        when(logRepository.save(any(SkillExecutionLog.class))).thenAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return inv.getArgument(0);
        });

        gateway().specReview(ctx(), req, spec);
        return saved;
    }

    private static SpecDocument spec(int version) {
        SpecDocument doc = new SpecDocument();
        doc.setId(5001L);
        doc.setRequirementId(1001L);
        doc.setVersion(version);
        doc.setContentMarkdown("# 需规 v" + version + "\n\n正文内容");
        return doc;
    }

    private AiResponse response(String content) {
        return new AiResponse(content, 100, 50, "stop", "resp-1", "deepseek-flash", 200,
                1200L, Instant.now().minusMillis(1200L), null);
    }

    @Test
    @DisplayName("③ 留痕必须带 specVersion —— 否则分不清这条意见是针对哪一版需规说的")
    void specReviewTraceCarriesSpecVersion() {
        List<SkillExecutionLog> rows = runSpecReview(spec(3));

        assertEquals(1, rows.size(), "一次预评审应留一条成功留痕，实际=" + rows.size());
        SkillExecutionLog row = rows.get(0);
        assertEquals(SkillStageEnum.SPEC_REVIEW.name(), row.getStage(), "留痕阶段应是 SPEC_REVIEW");
        assertTrue(row.getExecResultJson().contains("\"specVersion\":3"),
                "版本号没进独 exec_result_json，过期判定就无从做起；实际=" + row.getExecResultJson());
    }

    @Test
    @DisplayName("换一版文档时写出的版本号跟着变 —— 排除「硬写一个常数」")
    void specVersionIsNotHardcoded() {
        List<SkillExecutionLog> rows = runSpecReview(spec(7));

        assertTrue(rows.get(0).getExecResultJson().contains("\"specVersion\":7"),
                "v7 的文档必须写 7；若仍是 3，说明版本号是硬写的；实际="
                        + rows.get(0).getExecResultJson());
    }

    @Test
    @DisplayName("没有需规文档时不写 specVersion 键 —— 不知道 ≠ 版本 0")
    void missingSpecDoesNotWriteVersionKey() {
        List<SkillExecutionLog> rows = runSpecReview(null);

        String json = rows.get(0).getExecResultJson();
        assertFalse(json.contains("specVersion"),
                "拿不到文档时不许编一个版本号（写 0 会被读成「v0 的意见」）；实际=" + json);
    }

    /** R7 用的直通事务管理器：{@code TransactionTemplate.execute} 直接执行回调，不做真实事务。 */
    private static org.springframework.transaction.PlatformTransactionManager passThroughTx() {
        return new org.springframework.transaction.PlatformTransactionManager() {
            @Override
            public org.springframework.transaction.TransactionStatus getTransaction(
                    org.springframework.transaction.TransactionDefinition definition) {
                return new org.springframework.transaction.support.SimpleTransactionStatus();
            }

            @Override
            public void commit(org.springframework.transaction.TransactionStatus status) {
                // no-op
            }

            @Override
            public void rollback(org.springframework.transaction.TransactionStatus status) {
                // no-op
            }
        };
    }
}
