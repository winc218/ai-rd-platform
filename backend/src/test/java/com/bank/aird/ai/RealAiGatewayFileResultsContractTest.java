package com.bank.aird.ai;

import com.bank.aird.entity.ModelConfig;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.service.ModelConfigService;
import com.bank.aird.service.parse.AiStructuredOutputService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.stubbing.Answer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * <b>⑤⑥⑦ fileResults 的字段契约接线</b>（卡点 B / 卡点 C 的回归护栏）。
 *
 * <p>这里验的是 {@code RealAiGateway.fileResults} 把 SKILL 原样输出接住的两件事：</p>
 * <ol>
 *   <li><b>文件名归一化</b>：生成侧按 SKILL 给 {@code fileName}、按旧 schema 只给 {@code path}、
 *       或两者都没有，都必须产出可用文件名——否则下游 {@code artifact_result.file_name NOT NULL} 直接炸 500。</li>
 *   <li><b>评审结论 fail-closed</b>：评审输出能解析成 JSON 但既无 {@code overallPassed} 也无
 *       {@code passed} 时，必须留痕并抛 {@link AiOutputInvalidException}；
 *       <b>不能</b>像旧实现那样静默当成「未通过」一路跑下去（那正是卡点 C：永远不通过、零痕迹）。</li>
 * </ol>
 */
class RealAiGatewayFileResultsContractTest {

    private static final String GEN_WITH_SKILL_FIELDS = """
            {"summary":"实现批量转账通知",
             "files":[{"fileName":"src/main/java/Demo.java","changeType":"CREATE",
                       "content":"class Demo {}","storyRefs":["S1"],"taskRefs":["T1"]}]}""";

    private static final String GEN_WITH_OLD_PATH_ONLY = """
            {"files":[{"path":"src/main/java/Legacy.java","content":"class Legacy {}"}]}""";

    private static final String GEN_WITHOUT_ANY_NAME = """
            {"files":[{"content":"class Anon {}"}]}""";

    /** SKILL {@code e2e_code_review/SKILL.md} 原样：只有 overallPassed，没有 passed。 */
    private static final String REVIEW_SKILL_SHAPE = """
            {"summary":"整体可交付","overallPassed":true,
             "issues":[],"files":[{"fileName":"src/main/java/Demo.java","score":92,"passed":true}]}""";

    /** 能解析成 JSON，但没有任何结论字段——必须 fail-closed。 */
    private static final String REVIEW_WITHOUT_VERDICT = """
            {"summary":"看起来还行","issues":[]}""";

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
            SkillStageEnum.CODE_GENERATE, MergedStageEnum.CODE_GEN_REVIEW, 1001L);

    {
        req.setId(1001L);
        req.setContentText("实现一个批量转账结果通知功能");
    }

    /** 生成 + 评审各一次 HTTP 成功；{@code parseStage} 按被解析的正文分流。 */
    private void stubTwoCalls(String genContent, String revContent) {
        stubTwoCallsWithLevels(genContent, revContent, 1, 1);
    }

    /** 同上，但分别指定生成侧 / 评审侧解析链给出的级别（L1–L5）。 */
    private void stubTwoCallsWithLevels(String genContent, String revContent,
                                        int genLevel, int revLevel) {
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
                new PromptAssembler.Assembled(SkillStageEnum.CODE_GENERATE, 1L, "skill", "技能", 2L,
                        "1.0.0", false, "system", "user", List.of(), false));
        when(aiClient.chat(anyString(), anyString(), anyInt(), any()))
                .thenReturn(response(genContent))
                .thenReturn(response(revContent));
        when(runRecorder.recordSuccess(any(), any(), any(), anyString(), anyString(), any()))
                .thenReturn(1L);

        // 生成侧 / 评审侧按调用顺序区分：stubTwoCalls 里 chat 是先生成后评审，
        // parseStage 也就恒为第 1 次=生成、第 2 次=评审。
        // 不能用正文里的 "files" 判断——评审 SKILL 原样输出里也带 files 数组（逐文件 passed），
        // 那样会把评审侧的级别错当成生成侧的。
        java.util.concurrent.atomic.AtomicInteger parseSeq =
                new java.util.concurrent.atomic.AtomicInteger();
        Answer<AiStructuredOutputService.StageParseResult<Map>> byContent = inv -> {
            String content = inv.getArgument(3);
            int seq = parseSeq.getAndIncrement();
            Map<String, Object> parsed = content.contains("\"files\"") || content.contains("overallPassed")
                    || content.contains("\"summary\"") ? SkillOutputAdapterAsMap.parse(content) : null;
            if (parsed == null) {
                return new AiStructuredOutputService.StageParseResult<>(null, "{}", 4, true, true, false, 5L);
            }
            // 按顺序取各自的真实级别，旧桩一律写 0——而 0 在 ResilientJsonParser 里不存在，桩自己就在编数。
            int level = seq == 0 ? genLevel : revLevel;
            return new AiStructuredOutputService.StageParseResult<>(parsed, content, level, false, false, false, 5L);
        };
        when(structuredOutput.parseStage(anyString(), any(), anyString(), anyString(),
                any(), any(), anyBoolean())).thenAnswer(byContent);
    }

    private AiResponse response(String content) {
        return new AiResponse(content, 100, 50, "stop", "resp-1", "deepseek-flash", 200,
                1200L, Instant.now().minusMillis(1200L), null);
    }

    @Test
    @DisplayName("SKILL 原样输出（overallPassed）时不再抛异常，且逐文件 passed 合并进 files")
    void skillShapeReviewIsAcceptedInsteadOfSilentlyFailing() {
        stubTwoCalls(GEN_WITH_SKILL_FIELDS, REVIEW_SKILL_SHAPE);

        AiResult<List<Map<String, Object>>> result = gateway.fileResults(ctx, req, null,
                MergedStageEnum.CODE_GEN_REVIEW, 1, false);

        assertNotNull(result);
        assertEquals(1, result.value().size());
        assertEquals("src/main/java/Demo.java", result.value().get(0).get("fileName"));
        // 卡点 B：AutoLoopOrchestrator 判据读的就是这个键，不合并就会永远判「未达标」
        assertEquals(Boolean.TRUE, result.value().get(0).get("passed"),
                "评审通过必须合并进生成侧 files，否则真实模式下 passed 恒 null（卡点 B）");
        assertEquals(92, result.value().get(0).get("score"), "评分也要合并，artifact 行才有内容");
        // 7 参重载（级别未知的那批调用点）也没被调用，才算「一条失败留痕都没有」
        verify(runRecorder, times(0)).recordFailure(any(), any(), any(), anyString(), anyLong(), any(), any());
        verify(runRecorder, times(0)).recordFailure(any(), any(), any(), anyString(), anyLong(), any(), any(), any());
    }

    @Test
    @DisplayName("评审漏评某个文件时，该文件 passed 保持缺失且整体不放行")
    void fileMissingFromReviewStaysUnresolvedAndBlocksRelease() {
        String genTwo = """
                {"files":[
                  {"fileName":"A.java","content":"class A {}"},
                  {"fileName":"B.java","content":"class B {}"}]}""";
        String revOne = """
                {"overallPassed":true,"issues":[],
                 "files":[{"fileName":"A.java","score":90,"passed":true}]}""";
        stubTwoCalls(genTwo, revOne);

        AiResult<List<Map<String, Object>>> result = gateway.fileResults(ctx, req, null,
                MergedStageEnum.CODE_GEN_REVIEW, 1, false);

        assertEquals(2, result.value().size());
        assertEquals(Boolean.TRUE, result.value().get(0).get("passed"));
        assertNull(result.value().get(1).get("passed"),
                "模型漏评 B.java：不能补 true（假通过）也不能补 false（假不通过），必须保持缺失");

        // 复刻 AutoLoopOrchestrator 的放行判据，确认这种情况确实会阻断
        boolean allPassed = true;
        for (Map<String, Object> fr : result.value()) {
            if (!Boolean.TRUE.equals(fr.get("passed"))) {
                allPassed = false;
            }
        }
        assertFalse(allPassed, "存在漏评文件时必须阻断，让人看见问题");
    }

    @Test
    @DisplayName("旧 schema 只给 path 时，文件名自动兜底成 fileName")
    void pathOnlyGenerationStillProducesFileName() {
        stubTwoCalls(GEN_WITH_OLD_PATH_ONLY, REVIEW_SKILL_SHAPE);

        AiResult<List<Map<String, Object>>> result = gateway.fileResults(ctx, req, null,
                MergedStageEnum.CODE_GEN_REVIEW, 1, false);

        assertEquals("src/main/java/Legacy.java", result.value().get(0).get("fileName"));
    }

    @Test
    @DisplayName("fileName 与 path 都没有时兜底 unknown-0，绝不返回 null 撞 NOT NULL 约束")
    void namelessGenerationFallsBackToUnknownIndex() {
        stubTwoCalls(GEN_WITHOUT_ANY_NAME, REVIEW_SKILL_SHAPE);

        AiResult<List<Map<String, Object>>> result = gateway.fileResults(ctx, req, null,
                MergedStageEnum.CODE_GEN_REVIEW, 1, false);

        assertEquals("unknown-0", result.value().get(0).get("fileName"));
    }

    @Test
    @DisplayName("⑤ 生成侧留痕必须写解析链真算出的级别，不能硬写 0")
    void generationTraceCarriesRealParseLevelInsteadOfHardcodedZero() {
        // 生成侧这次解析落在 L3（括号包裹），评审侧是 L1（直出 JSON）。
        // 旧实现 parseFiles 只取 .value()，level 被丢掉，:285 只能硬写 0 ——
        // 于是「解析链跑了、退到第 3 级」这条事实在留痕里变成 0（一个不存在的档位），
        // 页面上既看不到降级，ParseQualityRecorder 的 L1–L5 分布里还会多出一个 0 号桶。
        stubTwoCallsWithLevels(GEN_WITH_SKILL_FIELDS, REVIEW_SKILL_SHAPE, 3, 1);

        gateway.fileResults(ctx, req, null, MergedStageEnum.CODE_GEN_REVIEW, 1, false);

        ArgumentCaptor<Map<String, Object>> extra = ArgumentCaptor.forClass(Map.class);
        verify(runRecorder, times(2)).recordSuccess(any(), any(), any(), anyString(), anyString(),
                extra.capture());
        java.util.List<Object> levels = extra.getAllValues().stream()
                .map(e -> e.get("parseLevel")).toList();
        assertTrue(levels.contains(3),
                "生成侧留痕写的必须是解析链真算出的 L3；写 0 等于把一个不存在的档位当事实存进库，实际：" + levels);
        assertFalse(levels.contains(0),
                "0 不是解析链的合法级别（只有 L1–L5），出现 0 说明真值又被丢了一次，实际：" + levels);
    }

    @Test
    @DisplayName("评审无任何结论字段时 fail-closed：留痕一次并抛 502，不许静默当未通过")
    void reviewWithoutVerdictFieldFailsClosedWithTrace() {
        stubTwoCalls(GEN_WITH_SKILL_FIELDS, REVIEW_WITHOUT_VERDICT);

        AiOutputInvalidException ex = assertThrows(AiOutputInvalidException.class,
                () -> gateway.fileResults(ctx, req, null, MergedStageEnum.CODE_GEN_REVIEW, 1, false));

        assertTrue(ex.getMessage().contains("缺少评审结论字段"), "错误文案要说清是缺结论字段，而不是笼统的解析失败");
        // 这条走的是「解析成功、但结论字段缺失」→ 解析链给的级别是 L1（直出 JSON），
        // 留痕必须带上这个 1；不是解析失败那批的 L4/L5。
        verify(runRecorder, times(1)).recordFailure(any(), any(), eq(AiErrorCode.AI_OUTPUT_INVALID),
                anyString(), anyLong(), any(), any(), eq(1));
    }

    /** 直接复用生产适配器把 JSON 转 Map，保证测试喂进去的数据形状与真实链路一致。 */
    private static final class SkillOutputAdapterAsMap {
        @SuppressWarnings("unchecked")
        static Map<String, Object> parse(String content) {
            Map<String, Object> out = new LinkedHashMap<>();
            Map<String, Object> verdict = SkillOutputAdapter.toReviewVerdict(content);
            if (verdict != null) {
                out.putAll(verdict);
                return out;
            }
            List<Map<String, Object>> files = SkillOutputAdapter.toFileResults(content);
            if (files != null) {
                out.put("files", files);
                return out;
            }
            return out;
        }
    }
}
