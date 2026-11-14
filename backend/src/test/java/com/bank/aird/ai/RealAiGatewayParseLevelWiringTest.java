package com.bank.aird.ai;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.service.ModelConfigService;
import com.bank.aird.service.codegen.TestReportComposer;
import com.bank.aird.config.AiParseConfig;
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
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * <b>⑤⑥⑦ fileResults 的解析级别接线</b>：{@code parseFiles} 算出了 level，必须把它带出去落库。
 *
 * <p><b>缺陷</b>：{@code parseFiles} 的真实返回类型是 {@code List<Map<String,Object>>}，
 * 而它内部调的 {@code structuredOutput.parseStage(...)} 返回的
 * {@link AiStructuredOutputService.StageParseResult} 第二个字段就是 {@code level}
 * （{@link ResilientJsonParser} 真算出来的 L1~L5）。函数只取了 {@code .value()}，
 * {@code level} 从头到尾没被读出来，装不进返回类型。于是调用点只能硬写：</p>
 *
 * <pre>{@code
 * Long genRunId = recordSuccess(genCtx, genOut, stage.name(), files, 0, false);
 * }</pre>
 *
 * <p>那个 {@code 0} 不是「没有分级解析链」——分级链就在同一个方法里真跑了；
 * 它是「算出来了但没接上」。与 {@code AiRunRecorder.setParseLevel(null)} 是同一个形状的缺陷。</p>
 *
 * <p><b>本类用真的解析链</b>（真的 {@link ResilientJsonParser} + 真的
 * {@link AiStructuredOutputService} + 真的 {@link AiRunRecorder}），只有 HTTP 客户端和
 * 数据库是桩。断言的是 <b>{@code SkillExecutionLogRepository.save} 收到的落库行</b>，
 * 也就是最终进 {@code skill_execution_log.parse_level} 的那个值。</p>
 *
 * <p><b>为什么用两种输入</b>：如果实现里又硬写一个常数（0 或 1 或 2），
 * 这两种输入里必有一种对不上。只有真把解析链算出的值传下来，两条才能同时绿。</p>
 */
class RealAiGatewayParseLevelWiringTest {

    /**
     * L2：整体不是合法 JSON（外面裹着 markdown 围栏），剥掉围栏后可解析。
     *
     * <p>{@link ResilientJsonParser} 的 L1 判据是「整段直接 bind 成功」，带围栏必然不成立，
     * 于是落到 L2 提取围栏内容 —— 级别确定为 {@code LEVEL_FENCED = 2}，与目标类型无关，
     * 不会随 schema 演进漂移。</p>
     */
    private static final String GEN_FENCED_L2 = """
            ```json
            {"summary":"实现批量转账通知",
             "files":[{"fileName":"src/main/java/Demo.java","changeType":"CREATE",
                       "content":"class Demo {}"}]}
            ```""";

    /** L1：整段就是合法 JSON，直接 bind 成功 → {@code LEVEL_DIRECT = 1}。 */
    private static final String GEN_DIRECT_L1 = """
            {"summary":"实现批量转账通知",
             "files":[{"fileName":"src/main/java/Demo.java","changeType":"CREATE",
                       "content":"class Demo {}"}]}""";

    /** 评审侧输出：合法 JSON 且有 overallPassed，不会 fail-closed。 */
    private static final String REVIEW_OK = """
            {"summary":"整体可交付","overallPassed":true,"issues":[],
             "files":[{"fileName":"src/main/java/Demo.java","score":92,"passed":true}]}""";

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
    private RealAiGateway gateway(String humanConfirmMinLevel) {
        MockEnvironment env = new MockEnvironment();
        AiParseConfig cfg = new AiParseConfig(env);
        if (humanConfirmMinLevel != null) {
            // 必须走 setter：AiParseConfig 的级别阈值是 @Value 字段，
            // 手工 new 时字段取的是声明处的默认值（4），env 里设的属性对它不生效
            //（只有 maxRetriesFor 那条路径会读 environment）。写成 env.setProperty 会让
            // 「阈值调到 L2」这条用例静默失效——桩看起来打了，其实没打上。
            env.setProperty("app.ai.parse.human-confirm-min-level", humanConfirmMinLevel);
            cfg.setHumanConfirmMinLevel(Integer.parseInt(humanConfirmMinLevel));
        }
        // recordQuality=false（与生产调用一致），requirementId 也传 null，质量记录器不触库
        AiStructuredOutputService structuredOutput = new AiStructuredOutputService(
                new ResilientJsonParser(cfg), new ParseQualityRecorder(null, cfg, new IdGenerator()),
                new AiPromptEnhancer(), cfg);
        AiRunRecorder runRecorder = new AiRunRecorder(logRepository, new IdGenerator(), passThroughTx());
        return new RealAiGateway(aiClient, modeService, modelConfigService,
                new AiRetryPolicyFactory(), promptAssembler, structuredOutput, runRecorder,
                new TestReportComposer());
    }

    private AiCallContext ctx() {
        return AiCallContext.of(SkillStageEnum.CODE_GENERATE, MergedStageEnum.CODE_GEN_REVIEW, 1001L);
    }

    /** 生成 + 评审各一次 HTTP 成功，并把落库行按顺序收集起来。 */
    private List<SkillExecutionLog> runAndCaptureRows(String genContent, String humanConfirmMinLevel) {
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

        when(modeService.decide()).thenReturn(new AiModeService.Decision(AiMode.REAL, "测试", modelConfig, false));
        when(modeService.current()).thenReturn(AiMode.REAL);
        when(modelConfigService.decryptApiKey("enc-key")).thenReturn("sk-test-0000");
        when(promptAssembler.assemble(any(), any(), any(), any())).thenReturn(
                new PromptAssembler.Assembled(SkillStageEnum.CODE_GENERATE, 1L, "skill", "技能", 2L,
                        "1.0.0", false, "system", "user", List.of(), false));
        when(aiClient.chat(anyString(), anyString(), anyInt(), any()))
                .thenReturn(response(genContent))
                .thenReturn(response(REVIEW_OK));

        List<SkillExecutionLog> saved = new ArrayList<>();
        when(logRepository.save(any(SkillExecutionLog.class))).thenAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return inv.getArgument(0);
        });

        gateway(humanConfirmMinLevel).fileResults(ctx(), req, null,
                MergedStageEnum.CODE_GEN_REVIEW, 1, false);
        return saved;
    }

    private AiResponse response(String content) {
        return new AiResponse(content, 100, 50, "stop", "resp-1", "deepseek-flash", 200,
                1200L, Instant.now().minusMillis(1200L), null);
    }

    @Test
    @DisplayName("生成侧落到 L2 时，留痕的 parseLevel 必须是解析链算出的 2，不是硬写的 0")
    void fencedGenerationPersistsRealLevelTwo() {
        List<SkillExecutionLog> rows = runAndCaptureRows(GEN_FENCED_L2, null);

        assertNotNull(rows, "两次调用都应留痕");
        assertEquals(2, rows.size(), "生成 + 评审各一条留痕，实际=" + rows.size());

        SkillExecutionLog gen = rows.get(0);
        assertEquals(SkillStageEnum.CODE_GENERATE.name(), gen.getStage(), "第一条应是生成侧留痕");
        assertEquals(Integer.valueOf(ResilientJsonParser.LEVEL_FENCED), gen.getParseLevel(),
                "解析链真算出来是 L2，落库却是 0 —— 值算出来了没接上");
        assertTrue(gen.getExecResultJson().contains("\"parseLevel\":2"),
                "列与 exec_result_json 必须说同一个事实，实际=" + gen.getExecResultJson());
    }

    @Test
    @DisplayName("生成侧落到 L1 时，留痕的 parseLevel 必须是 1 —— 排除「又写死一个常数」")
    void directGenerationPersistsRealLevelOne() {
        List<SkillExecutionLog> rows = runAndCaptureRows(GEN_DIRECT_L1, null);

        SkillExecutionLog gen = rows.get(0);
        assertEquals(Integer.valueOf(ResilientJsonParser.LEVEL_DIRECT), gen.getParseLevel(),
                "同一段代码在 L1 输入下必须给出 1；若还是 2 或 0，说明值是硬写的");
    }

    @Test
    @DisplayName("需人工确认也来自解析链：把阈值降到 L2，留痕必须标 human-confirm 而不是 SUCCESS")
    void needsHumanConfirmComesFromParseChainNotHardcodedFalse() {
        List<SkillExecutionLog> rows = runAndCaptureRows(GEN_FENCED_L2, "2");

        SkillExecutionLog gen = rows.get(0);
        assertEquals(AiRunRecorder.STATUS_HUMAN_CONFIRM, gen.getExecStatus(),
                "阈值调到 L2 后，L2 就属于「需人工确认」，状态列必须跟着变");
        assertTrue(gen.getExecResultJson().contains("\"needsHumanConfirm\":true"),
                "同一个 extra 里的 needsHumanConfirm 也必须是真的，实际=" + gen.getExecResultJson());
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

    /** 供将来的用例显式引用，避免「未使用」告警时误删。 */
    @SuppressWarnings("unused")
    private static Map<String, Object> extra(String key, Object value) {
        return Map.of(key, value);
    }
}
