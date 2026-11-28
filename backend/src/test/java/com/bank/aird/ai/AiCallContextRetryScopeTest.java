package com.bank.aird.ai;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.CodeGenFile;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.dto.codegen.FileRetryRequest;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.repository.CodeGenFileRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.service.MockAiService;
import com.bank.aird.service.codegen.FileLevelRetryService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;

import java.time.Instant;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * {@code AiCallContext} 上的「按文件重做」契约：<b>加字段而不是加参数</b>。
 *
 * <p>本类钉三件事，每一件都对应一条会在半年后炸的缺陷形态：</p>
 * <ol>
 *   <li><b>作用域为空时行为逐字节不变</b>：整任务生成每一天都在跑，25 处既有 stub 的期望值都建立在
 *       {@code MockAiService} 的确定性输出上。给 {@code fileResults} 加第 7 个参数会让它们<b>编译期就红</b>，
 *       而"顺手在空作用域时也插一段 prompt"会让它们<b>静默漂移</b>——后者更贵。</li>
 *   <li><b>重建上下文不许手写全参构造</b>：{@code RealAiGateway.fileResults} 一次调用内部跑两步
 *       （生成 + 评审），必须换阶段，只能重建。漏掉 {@code fileRetry} 的后果是<b>编译通过、单测大多也通过</b>，
 *       只有真跑时才表现为"模型看不到上一版、从头写一遍"（付两份 token，仍叫"只改这一处"）。</li>
 *   <li><b>输入超限必须零调用</b>：截断之后拿半个文件让模型改，产出的是"看起来成功、实则更坏"的一版。</li>
 * </ol>
 */
@SpringBootTest
class AiCallContextRetryScopeTest {

    private static final String PATH_B = "src/main/java/com/bank/gen/BetaService.java";
    private static final String OLD_CONTENT = "package com.bank.gen;\n\npublic class BetaService {\n    void b() {}\n}\n";

    @Autowired
    private MockAiService mockAiService;
    @Autowired
    private PromptAssembler promptAssembler;
    @Autowired
    private AiPromptVars promptVars;
    @Autowired
    private FileLevelRetryService fileLevelRetryService;
    @Autowired
    private CodeGenFileRepository fileRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private IdGenerator idGenerator;

    @MockBean
    private AiGateway aiGateway;

    // ---------- J14 / AC15 ----------

    @Test
    @DisplayName("J14 fileRetry 为空时 Mock 输出与 5 参旧入口逐字节相同（配成 COMPLIANT 也一样）")
    void j14EmptyScopeKeepsLegacyBytes() {
        Requirement req = requirement();
        UserStory story = story(req);

        List<Map<String, Object>> legacy = mockAiService.generateFileResults(
                req, story, MergedStageEnum.CODE_GEN_REVIEW, 1, false);

        List<Map<String, Object>> withEmptyScope = mockAiService.generateFileResults(
                req, story, MergedStageEnum.CODE_GEN_REVIEW, 1, false,
                AiCallContext.FileRetryScope.EMPTY, MockAiService.FileRetryMockMode.COMPLIANT);

        assertEquals(legacy, withEmptyScope,
                "作用域为空时，哪怕模式被配成 COMPLIANT，产出也必须与旧入口逐字节相同。"
                        + "否则一次全局配置改动会把所有既有整任务生成用例的期望值一起改掉");
        assertEquals(3, legacy.size(), "LEGACY 每故事固定 3 个文件（1529 条基线的形状）");
    }

    @Test
    @DisplayName("J14' 6 参兼容构造器仍在：既有调用点与 25 处 stub 一行不用改（hasFileRetry=false）")
    void j14CompatibilityConstructorStillCompilesAndMeansNoRetry() {
        AiCallContext ctx = new AiCallContext(SkillStageEnum.CODE_GENERATE,
                MergedStageEnum.CODE_GEN_REVIEW, 1L, null, 0, 1L);

        assertNotNull(ctx.fileRetry(), "紧凑构造器把 null 规范成空作用域，下游永不做 null 判断");
        assertFalse(ctx.hasFileRetry(), "6 参构造 = 不是文件级重做");
    }

    // ---------- J16 / AC15④ ----------

    @Test
    @DisplayName("J16 重建上下文走 withStages：fileRetry 不丢；withFileRetry(null) 只清内容、不破纪律")
    void j16ContextRebuildPreservesScope() {
        AiCallContext.FileRetryScope scope = new AiCallContext.FileRetryScope(
                List.of(new AiCallContext.RetryFile(PATH_B, OLD_CONTENT)), List.of(PATH_B));
        AiCallContext ctx = new AiCallContext(SkillStageEnum.CODE_GENERATE,
                MergedStageEnum.CODE_GEN_REVIEW, 1L, "打回意见", 2, 99L, scope);

        AiCallContext gen = ctx.withStages(SkillStageEnum.CODE_GENERATE, MergedStageEnum.CODE_GEN_REVIEW, 2);
        assertEquals(scope, gen.fileRetry(),
                "生成那次必须带着作用域：不带就等于模型看不到上一版，从头写一遍");
        assertEquals(2, gen.round(), "withStages 的重载必须采用方法参数里的 round，而不是 ctx.round()");
        assertEquals(99L, gen.generationTaskId());
        assertEquals("打回意见", gen.rejectReason());

        AiCallContext review = gen.withStages(SkillStageEnum.CODE_REVIEW, MergedStageEnum.CODE_GEN_REVIEW, 2)
                .withFileRetry(null);
        assertFalse(review.hasFileRetry(),
                "评审那次要清空作用域：评审的输出契约是评审结论 JSON，"
                        + "「只输出这些路径」对它是噪音，旧内容还会让它多付一份 token");
        assertEquals(SkillStageEnum.CODE_REVIEW, review.skillStage(), "清内容不许顺手把阶段也清掉");
        assertEquals(99L, review.generationTaskId(), "withFileRetry 只换内容，其余字段一个都不动");
    }

    // ---------- J17：RETRY 块只在非空时出现 ----------

    @Test
    @DisplayName("J17 RETRY 块只在 fileRetry 非空时出现；出现时带旧内容原文与已知路径清单")
    void j17RetryBlockAppearsOnlyWhenScopeIsNotEmpty() {
        Requirement req = requirement();
        AiCallContext.FileRetryScope scope = new AiCallContext.FileRetryScope(
                List.of(new AiCallContext.RetryFile(PATH_B, OLD_CONTENT)),
                List.of(PATH_B, "src/main/java/com/bank/gen/AlphaService.java"));

        AiCallContext withoutScope = new AiCallContext(SkillStageEnum.CODE_GENERATE,
                MergedStageEnum.CODE_GEN_REVIEW, req.getId(), null, 1, 1L);
        String plain = promptAssembler.assemble(SkillStageEnum.CODE_GENERATE, withoutScope, req, null)
                .userContent();
        assertFalse(plain.contains(PromptAssembler.RETRY_FILES_BEGIN),
                "作用域为空时一个字节都不许多写：这段 prompt 被 25 处既有调用点共用，"
                        + "在这里插一段等于替所有无关调用点改了模型输入");

        AiCallContext withScope = withoutScope.withFileRetry(scope);
        String retried = promptAssembler.assemble(SkillStageEnum.CODE_GENERATE, withScope, req, null)
                .userContent();
        assertTrue(retried.contains(PromptAssembler.RETRY_FILES_BEGIN),
                "带作用域时必须出现 RETRY 块：" + retried);
        assertTrue(retried.contains(PromptAssembler.RETRY_FILES_END));
        assertTrue(retried.contains(OLD_CONTENT.trim()),
                "必须把上一版内容**原文**喂进去，否则'只改这一处'就是'重写一遍'");
        assertTrue(retried.contains("只输出这些路径"), retried);
        assertTrue(retried.contains("src/main/java/com/bank/gen/AlphaService.java"),
                "已知路径清单要喂给模型（防它虚构引用），但只给路径不给内容");

        // 白名单变量同一口径：空作用域取空串，不是字面量占位符
        Map<String, String> emptyVars = promptVars.of(SkillStageEnum.CODE_GENERATE, withoutScope, req, null)
                .asMap();
        assertEquals("", emptyVars.get("retryFilePaths"));
        assertEquals("", emptyVars.get("retryFileContents"));
        assertEquals("", emptyVars.get("knownFilePaths"));
        Map<String, String> vars = promptVars.of(SkillStageEnum.CODE_GENERATE, withScope, req, null).asMap();
        assertEquals(PATH_B, vars.get("retryFilePaths"));
        assertTrue(vars.get("retryFileContents").contains(OLD_CONTENT.trim()));
    }

    // ---------- AC14②：体量护栏 → 409 且零调用 ----------

    @Test
    @DisplayName("AC14② 旧内容合计超 app.ai.max-input-chars → 409、AiClient 零调用、产物零变化")
    void ac14bOversizedInputIsRejectedWithoutAnyModelCall() {
        Requirement req = requirement();
        int limit = (int) org.springframework.test.util.ReflectionTestUtils.getField(
                fileLevelRetryService, "maxInputChars");
        String huge = "x".repeat(limit + 1000);

        CodeGenTask task = task(req);
        CodeGenFile row = file(task.getId(), PATH_B, huge);
        fileRepository.save(row);

        List<String> before = fileRepository.findByTaskIdOrderByFilePathAsc(task.getId())
                .stream().map(CodeGenFile::getSha256).toList();

        BusinessException e = assertThrows(BusinessException.class,
                () -> fileLevelRetryService.retryFiles(task.getId(), 7L, "张开发",
                        new FileRetryRequest(List.of(PATH_B), null, null)),
                "超限必须拒绝执行，不许静默截断后仍然调用");
        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("max-input-chars"), "要点名是哪个上限：" + e.getMessage());
        assertTrue(e.getMessage().contains("减少勾选"), "要给出可执行的动作：" + e.getMessage());

        verify(aiGateway, never()).fileResults(any(), any(), any(), any(), anyInt(), anyBoolean());
        assertEquals(before, fileRepository.findByTaskIdOrderByFilePathAsc(task.getId())
                        .stream().map(CodeGenFile::getSha256).toList(),
                "被拒之后产物一个字节都不许动");
        assertNull(codeGenTaskRepository.findById(task.getId()).orElseThrow().getErrorMessage(),
                "前置校验失败不是'模型调用失败'，不该写 errorMessage");
    }

    // ---------- J16′：真实网关的两次重建（AC16 里"最阴"那一条的唯一出口） ----------

    /**
     * <b>为什么必须有这一条</b>：{@code withFileRetry(null)} 若被误用到<b>生成</b>那次，模型就看不到旧内容、
     * 从头写一遍——而"未勾选行内容不变""路径集合不变""越界丢弃"这些断言<b>全都照样绿</b>
     * （库内合并是按路径做的，跟模型看没看到旧内容无关）。也就是说：AC1/AC2/AC3/AC4 全部绿，
     * 只有看 prompt 才发现"只改这一处"其实变成了"重写一遍"。
     *
     * <p>所以这条断言钉在<b>网关把什么上下文交给了 prompt 装配</b>上：
     * 第一次（生成）必须带着作用域，第二次（评审）必须清空。两个方向都验，
     * 免得有人为了"让这条绿"把评审也带上——那会让评审多付一份 token，并把结论带偏。</p>
     *
     * <p>{@code withStages} 漏字段同样在这里红：漏了 {@code fileRetry} 的后果不是编译错，
     * 是"模型看不到上一版"。</p>
     */
    @Test
    @DisplayName("J16′ 真实网关：生成那次带作用域、评审那次清空（withFileRetry(null) 误用到生成会红）")
    void j16bRealGatewayKeepsScopeForGenerationAndClearsItForReview() {
        AiClient aiClient = org.mockito.Mockito.mock(AiClient.class);
        AiModeService modeService = org.mockito.Mockito.mock(AiModeService.class);
        com.bank.aird.service.ModelConfigService modelConfigService =
                org.mockito.Mockito.mock(com.bank.aird.service.ModelConfigService.class);
        PromptAssembler assembler = org.mockito.Mockito.mock(PromptAssembler.class);
        com.bank.aird.service.parse.AiStructuredOutputService structuredOutput =
                org.mockito.Mockito.mock(com.bank.aird.service.parse.AiStructuredOutputService.class);
        AiRunRecorder runRecorder = org.mockito.Mockito.mock(AiRunRecorder.class);

        RealAiGateway gateway = new RealAiGateway(aiClient, modeService, modelConfigService,
                new AiRetryPolicyFactory(), assembler, structuredOutput, runRecorder,
                new com.bank.aird.service.codegen.TestReportComposer());

        com.bank.aird.entity.ModelConfig cfg = new com.bank.aird.entity.ModelConfig();
        cfg.setId(9001L);
        cfg.setBaseUrl("https://api.deepseek.com");
        cfg.setModel("deepseek-flash");
        cfg.setApiKeyEnc("enc-key");
        cfg.setTimeout(300);
        cfg.setMaxRetries(0);
        cfg.setTemperature(new java.math.BigDecimal("0.3"));
        cfg.setSupportsJsonSchema(false);
        cfg.setDefaultFlag(true);
        cfg.setActive(true);
        org.mockito.Mockito.when(modeService.decide())
                .thenReturn(new AiModeService.Decision(AiMode.REAL, "测试", cfg, false));
        org.mockito.Mockito.when(modelConfigService.decryptApiKey("enc-key")).thenReturn("sk-test-0000");
        org.mockito.Mockito.when(assembler.assemble(any(), any(), any(), any())).thenReturn(
                new PromptAssembler.Assembled(SkillStageEnum.CODE_GENERATE, 1L, "code_gen", "代码生成", 2L,
                        "1.0.0", false, "system", "user", List.of(), false));

        String genJson = "{\"files\":[{\"fileName\":\"" + PATH_B + "\",\"content\":\"class B {}\"}]}";
        String revJson = "{\"overallPassed\":true,\"issues\":[],"
                + "\"files\":[{\"fileName\":\"" + PATH_B + "\",\"score\":92,\"passed\":true}]}";
        org.mockito.Mockito.when(aiClient.chat(any(), any(), anyInt(), any()))
                .thenReturn(response(genJson), response(revJson));
        org.mockito.Mockito.when(runRecorder.recordSuccess(any(), any(), any(), any(), any(), any()))
                .thenReturn(1L);

        java.util.concurrent.atomic.AtomicInteger seq = new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.when(structuredOutput.parseStage(any(), any(), any(), any(),
                        any(), any(), anyBoolean()))
                .thenAnswer(inv -> new com.bank.aird.service.parse.AiStructuredOutputService.StageParseResult<>(
                        parseJsonMap(inv.getArgument(3)), inv.getArgument(3),
                        seq.getAndIncrement() == 0 ? 1 : 1, false, false, false, 5L));

        Requirement req = requirement();
        AiCallContext.FileRetryScope scope = new AiCallContext.FileRetryScope(
                List.of(new AiCallContext.RetryFile(PATH_B, OLD_CONTENT)), List.of(PATH_B));
        AiCallContext ctx = new AiCallContext(SkillStageEnum.CODE_GENERATE,
                MergedStageEnum.CODE_GEN_REVIEW, req.getId(), null, 2, 1L, scope);

        gateway.fileResults(ctx, req, null, MergedStageEnum.CODE_GEN_REVIEW, 2, false);

        org.mockito.ArgumentCaptor<AiCallContext> captor =
                org.mockito.ArgumentCaptor.forClass(AiCallContext.class);
        org.mockito.Mockito.verify(assembler, org.mockito.Mockito.times(2))
                .assemble(any(), captor.capture(), any(), any());
        List<AiCallContext> rebuilt = captor.getAllValues();

        assertTrue(rebuilt.get(0).hasFileRetry(),
                "生成那一次必须带着旧内容。这里为 false = withFileRetry(null) 误用到了生成那次（或 withStages 漏字段），"
                        + "后果是模型从头写一遍——而 AC1~AC4 全部照样绿，只有看 prompt 才发现");
        assertEquals(scope, rebuilt.get(0).fileRetry());
        assertFalse(rebuilt.get(1).hasFileRetry(),
                "评审那一次必须清空：评审看的是'这一版对不对'，旧内容会让它多付一份 token，"
                        + "「只输出这些路径」还会把结论带偏");
    }

    private AiResponse response(String content) {
        return new AiResponse(content, 100, 50, "stop", "resp-1", "deepseek-flash", 200,
                1200L, Instant.now().minusMillis(1200L), null);
    }

    /** 解析链的桩：把模型正文当 JSON 读成 Map（读不出来就返回 null，让 RealAiGateway 走 fail-closed）。 */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseJsonMap(String content) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readValue(content, Map.class);
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 脚手架 ====================

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-AI-CTX-" + r.getId());
        r.setTitle("上下文契约需求");
        r.setContentText("作为业务经办，我希望在线提交申请，以便快速发起业务流程。");
        r.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    private UserStory story(Requirement req) {
        UserStory s = new UserStory();
        s.setId(idGenerator.nextId());
        s.setCode("STORY-AI-" + req.getId());
        s.setRequirementId(req.getId());
        s.setTitle("在线提交申请");
        s.setDescription("在线提交申请的描述");
        s.setStoryPoint(3);
        s.setPriority(3);
        s.setVersion(1);
        s.setActive(true);
        s.setCreatedAt(Instant.now());
        s.setUpdatedAt(Instant.now());
        return s;
    }

    private CodeGenTask task(Requirement req) {
        CodeGenTask t = new CodeGenTask();
        t.setId(idGenerator.nextId());
        t.setRequirementId(req.getId());
        t.setMode(CodeGenMode.PLATFORM);
        t.setStatus(CodeGenStatus.GENERATED);
        t.setBranchName("feature/ai-ctx");
        t.setGitlabVerified(false);
        t.setRetryRound(0);
        t.setFileRetryRound(0);
        t.setCreatedAt(Instant.now());
        t.setUpdatedAt(Instant.now());
        return codeGenTaskRepository.save(t);
    }

    private CodeGenFile file(Long taskId, String path, String content) {
        CodeGenFile f = new CodeGenFile();
        f.setId(idGenerator.nextId());
        f.setTaskId(taskId);
        f.setFilePath(path);
        f.setContent(content);
        f.setSha256(GeneratedFileStoreSha.hex(content));
        f.setChangeHint("update");
        f.setCreatedAt(Instant.now());
        return f;
    }

    /**
     * 独立实现的 SHA-256。
     *
     * <p>{@code GeneratedFileStore.sha256} 在这里不可用：它是 {@code public static}，但它属于**被测实现**，
     * 拿它填夹具等于"夹具跟着被测实现走"——实现算错了，夹具一起错，后面"sha256 没更新"这类断言会一起绿。</p>
     */
    private static final class GeneratedFileStoreSha {
        private static String hex(String text) {
            try {
                java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
                byte[] digest = md.digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder(digest.length * 2);
                for (byte b : digest) {
                    sb.append(String.format("%02x", b));
                }
                return sb.toString();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
