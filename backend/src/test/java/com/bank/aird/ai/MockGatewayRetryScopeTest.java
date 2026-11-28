package com.bank.aird.ai;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.codegen.FileRetryRequest;
import com.bank.aird.dto.codegen.FileRetryVO;
import com.bank.aird.entity.CodeGenFile;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

/**
 * 「模型多返回了一个未勾选的路径」这件事，<b>按内容判还是按路径判，结论完全不同</b>。
 *
 * <p><b>真实模型不可能"原样回显"未勾选文件——它没拿到那些文件的旧内容。</b>
 * 所以 AC3 不是"常见场景"，它防的是<b>实现按路径判越界</b>（{@code p ∉ selected} 就报越界）。
 * 桩构造的"内容相同但路径未勾选"正是这条防线的试纸：<b>按路径判 → 红；按内容判 → 绿</b>。</p>
 *
 * <p>为什么这条判据值钱：真实模型与 Mock 都会把"本任务已有的文件"回显一遍。若按路径判，
 * 用户勾 1 个却收到"越界 7 个"——<b>提示本身变成噪音，用户会学会忽略它，包括真的那一次</b>。
 * 用 sha256 判"内容真的变没变"才让这条告警值钱。</p>
 *
 * <h3>本类第二部分：Mock 三模式各自可复现</h3>
 * <p>AC2 / AC3 / AC4 是<b>三对反向夹具</b>。夹具不可复现时，下一个人的处理方式是"放宽断言把它弄绿"——
 * 防线就是这么被拆掉的。所以这里逐档各断言两次调用结果<b>完全相等</b>，并把"这一档返回了什么"写成断言。</p>
 */
@SpringBootTest
class MockGatewayRetryScopeTest {

    private static final String PATH_A = "src/main/java/com/bank/gen/AlphaService.java";
    private static final String PATH_B = "src/main/java/com/bank/gen/BetaService.java";
    private static final String CONTENT_A = "package com.bank.gen;\n\npublic class AlphaService {\n    void a() {}\n}\n";
    private static final String CONTENT_B = "package com.bank.gen;\n\npublic class BetaService {\n    void b() {}\n}\n";

    @Autowired
    private MockAiService mockAiService;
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

    // ---------- J05 / AC3 ----------

    @Test
    @DisplayName("J05 未勾选但内容与旧版逐字节相同 → 不算越界：extraDiscarded 为空、库里那一行不变")
    void j05IdenticalEchoOfUnselectedPathIsNotOverreach() {
        Requirement req = requirement();
        CodeGenTask task = task(req);
        fileRepository.save(file(task.getId(), PATH_A, CONTENT_A));
        fileRepository.save(file(task.getId(), PATH_B, CONTENT_B));
        String shaABefore = sha256(CONTENT_A);

        String newB = CONTENT_B + "\n// 只改 B\n";
        // 桩 Gateway：返回 {B', A 的旧内容原样}。A 未勾选，但内容一个字节都没变。
        stubModel(entry(PATH_B, newB, "MODIFY"), entry(PATH_A, CONTENT_A, "MODIFY"));

        FileRetryVO vo = fileLevelRetryService.retryFiles(task.getId(), 7L, "张开发",
                new FileRetryRequest(List.of(PATH_B), null, null));

        assertTrue(vo.extraDiscarded().isEmpty(),
                "按'路径不在勾选集'判越界 → 这里会得到 [A] → 用户勾 1 个却被告知越界 1 个，"
                        + "提示变噪音，真的越界那次也会被忽略。实际：" + vo.extraDiscarded());
        assertFalse(vo.extraDiscarded().contains(PATH_A));
        assertEquals(1, vo.updated(), "只有 B 被写入（重复回显既不算越界，也不算一次修改）");
        assertEquals(FileRetryVO.SUCCESS, vo.result());

        CodeGenFile rowA = row(task.getId(), PATH_A);
        assertEquals(CONTENT_A, rowA.getContent(), "未勾选且内容相同的行必须一个字节不动");
        assertEquals(shaABefore, rowA.getSha256());

        CodeGenTask reloaded = codeGenTaskRepository.findById(task.getId()).orElseThrow();
        assertTrue(reloaded.getFileRetryExtraFiles() == null || reloaded.getFileRetryExtraFiles().isEmpty(),
                "没有越界时留痕列必须是空的（写空串，不是 NULL —— '记录了、一条都没有'要可区分）："
                        + reloaded.getFileRetryExtraFiles());
    }

    // ---------- Mock 三模式各自可复现 ----------

    @Test
    @DisplayName("Mock LEGACY：作用域为空/被配成 LEGACY 时，产出与 5 参旧入口逐字节相同")
    void legacyModeIsByteIdenticalToTheOldEntryPoint() {
        Requirement req = requirement();
        UserStory story = story(req);
        AiCallContext.FileRetryScope scope = scopeOf(PATH_B, CONTENT_B);

        List<Map<String, Object>> baseline = mockAiService.generateFileResults(
                req, story, MergedStageEnum.CODE_GEN_REVIEW, 1, false);
        List<Map<String, Object>> viaLegacyMode = mockAiService.generateFileResults(
                req, story, MergedStageEnum.CODE_GEN_REVIEW, 1, false, scope,
                MockAiService.FileRetryMockMode.LEGACY);

        assertEquals(baseline, viaLegacyMode, "LEGACY 档 = 与改动前逐字节相同（1529 条基线建在它上面）");
        assertEquals(3, viaLegacyMode.size(), "LEGACY 每故事固定 3 个文件");
    }

    @Test
    @DisplayName("Mock COMPLIANT：只返回勾选路径，内容由旧内容 + round 派生；两次调用完全相等")
    void compliantModeOnlyReturnsSelectedPaths() {
        Requirement req = requirement();
        UserStory story = story(req);
        AiCallContext.FileRetryScope scope = scopeOf(PATH_B, CONTENT_B);

        List<Map<String, Object>> first = mockAiService.generateFileResults(
                req, story, MergedStageEnum.CODE_GEN_REVIEW, 2, false, scope,
                MockAiService.FileRetryMockMode.COMPLIANT);
        List<Map<String, Object>> second = mockAiService.generateFileResults(
                req, story, MergedStageEnum.CODE_GEN_REVIEW, 2, false, scope,
                MockAiService.FileRetryMockMode.COMPLIANT);

        assertEquals(first, second, "同一档必须可复现：不可复现的夹具最终会被'放宽断言'处理掉");
        assertEquals(1, first.size(), "只返回勾选的那一条：" + pathsOf(first));
        assertEquals(PATH_B, first.get(0).get("fileName"));
        String content = String.valueOf(first.get(0).get("content"));
        assertTrue(content.startsWith(CONTENT_B), "内容必须由旧内容派生（模型是在旧版上改，不是从零写）");
        assertTrue(content.contains("第 2 轮"), "带轮次标记，用例才能证明'这一版是哪一轮的'");
    }

    @Test
    @DisplayName("Mock OVERREACH：COMPLIANT + 一个未勾选且内容真的变了的路径（多次调用完全相等）")
    void overreachModeAddsOneUnselectedChangedPath() {
        Requirement req = requirement();
        UserStory story = story(req);
        AiCallContext.FileRetryScope scope = scopeOf(PATH_B, CONTENT_B);

        List<Map<String, Object>> first = mockAiService.generateFileResults(
                req, story, MergedStageEnum.CODE_GEN_REVIEW, 1, false, scope,
                MockAiService.FileRetryMockMode.OVERREACH);
        List<Map<String, Object>> second = mockAiService.generateFileResults(
                req, story, MergedStageEnum.CODE_GEN_REVIEW, 1, false, scope,
                MockAiService.FileRetryMockMode.OVERREACH);

        assertEquals(first, second, "越界演示必须可复现，否则 AC2 的'已丢弃 1 个'会随机变绿/变红");
        assertEquals(2, first.size(), "COMPLIANT 的 1 条 + 越界的 1 条：" + pathsOf(first));

        List<String> paths = pathsOf(first);
        assertTrue(paths.contains(PATH_B), "被勾选的路径必须在");
        String extraPath = paths.stream().filter(p -> !PATH_B.equals(p)).findFirst().orElseThrow();
        assertTrue(scope.knownPaths().contains(extraPath), "越界那条要取任务里已有但没勾的路径：" + extraPath);
        String extraContent = String.valueOf(first.get(paths.indexOf(extraPath)).get("content"));
        assertNotEquals(CONTENT_A, extraContent,
                "越界那条的内容必须**真的变了**，否则它会被按'重复回显不算越界'放过，AC2 的夹具就空了");
        assertTrue(extraContent.contains("MockOverreachDemo"), extraContent);
    }

    // ==================== 脚手架 ====================

    private AiCallContext.FileRetryScope scopeOf(String selectedPath, String previousContent) {
        return new AiCallContext.FileRetryScope(
                List.of(new AiCallContext.RetryFile(selectedPath, previousContent)),
                List.of(PATH_A, PATH_B));
    }

    private List<String> pathsOf(List<Map<String, Object>> files) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> f : files) {
            out.add(String.valueOf(f.get("fileName")));
        }
        return out;
    }

    private void stubModel(Map<String, Object>... files) {
        AiRunMeta meta = new AiRunMeta(9_900_006L, AiMode.REAL, "test-model", "code_generate", "3.2.0",
                120L, 1000, 2000, "stop", Instant.now(), null);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(AiResult.of(List.of(files), meta));
    }

    private Map<String, Object> entry(String path, String content, String changeType) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fileName", path);
        m.put("content", content);
        m.put("changeType", changeType);
        return m;
    }

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-MOCK-RETRY-" + r.getId());
        r.setTitle("Mock 重做作用域需求");
        r.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    private UserStory story(Requirement req) {
        UserStory s = new UserStory();
        s.setId(idGenerator.nextId());
        s.setCode("STORY-MOCK-" + req.getId());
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
        t.setBranchName("feature/mock-retry-scope");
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
        f.setSha256(sha256(content));
        f.setChangeHint("update");
        f.setCreatedAt(Instant.now());
        return f;
    }

    private CodeGenFile row(Long taskId, String path) {
        return fileRepository.findByTaskIdOrderByFilePathAsc(taskId).stream()
                .filter(r -> path.equals(r.getFilePath())).findFirst()
                .orElseThrow(() -> new AssertionError("找不到路径：" + path));
    }

    /** 独立实现的 SHA-256（不复用被测类的哈希方法，避免"自己证明自己"）。 */
    private static String sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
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
