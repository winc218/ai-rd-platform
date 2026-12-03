package com.bank.aird.service.codegen;

import com.bank.aird.ai.AiGateway;
import com.bank.aird.ai.AiMode;
import com.bank.aird.ai.AiResult;
import com.bank.aird.ai.AiRunMeta;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenFile;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.SourceEnum;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenFileRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.identity.IdentityUnresolvedException;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.bank.aird.support.PlatformPush;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

/**
 * V42 生成产物落库（路径C 形态1 的前置）。
 *
 * <p><b>为什么这一笔值得单独钉</b>：在这之前，AI 产物只在内存里活一下（拼 FileBlob → push → 丢弃）。
 * 「导出补丁包」不是没写，是<b>没有素材</b>。而最容易写歪的两种形态是：</p>
 * <ol>
 *   <li><b>只数对、内容不对</b>：行数对得上，但存的是别的东西（比如把 diff 当内容存）。
 *       所以这里用<b>独立计算的</b> SHA-256 去比，不复用被测类自己的哈希方法（那等于自己证明自己）；</li>
 *   <li><b>追加而不是覆盖</b>：重试一次就多一份同名文件，导出包里两份都在，人只会 apply 到最后那份。</li>
 * </ol>
 *
 * <p><b>为什么走「身份阻断」这条路径</b>：它恰好就是路径C 的形状——平台生成完了，但 push 不出去。
 * 内容必须在这条路径上就有；如果只在 push 成功后写，最需要素材的那条路径反而是空的。
 * 同时它不需要任何网络（身份解析在提交之前就 fail-closed），断言因此是确定的。</p>
 */
// 路径A 声明：本类断言的是「平台建分支/提交/建 MR」，能力保留、默认已关（见 PlatformPush）。
@TestPropertySource(properties = PlatformPush.ENABLED)
@SpringBootTest
class GeneratedFileStoreTest {

    private static final String MODEL = "test-model-deepseek-v4";
    private static final String PATH_A = "src/main/java/com/bank/gen/TransferService.java";
    private static final String PATH_B = "src/main/java/com/bank/gen/TransferController.java";
    private static final String CONTENT_A = "package com.bank.gen;\n\npublic class TransferService {\n}\n";
    private static final String CONTENT_B = "package com.bank.gen;\n\npublic class TransferController {\n}\n";
    /**
     * 判据⑤ 专用路径：必须与上面两条不同。
     *
     * <p>那条用例里任务行会随外层事务一起回滚，拿不到 task_id 去查，只能按路径找；路径不唯一就
     * 会把别的用例留下的行数进来，测试变成「跑过几个用例」的函数。</p>
     */
    private static final String ROLLBACK_PATH = "src/main/java/com/bank/rollback/OnlyArtifact.java";
    private static final String ROLLBACK_CONTENT = "package com.bank.rollback;\n\npublic class OnlyArtifact {\n}\n";

    @Autowired
    private PlatformGenCoordinator coordinator;
    @Autowired
    private CrossRepoCoordinator crossRepoCoordinator;
    @Autowired
    private GeneratedFileStore store;
    @Autowired
    private CodeGenFileRepository fileRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private IdGenerator idGenerator;

    @MockBean
    private AiGateway aiGateway;

    @BeforeEach
    void resetMockState() {
        gitLabApiClient.resetMock();
    }

    // ---------- 判据①：行数 == 生成文件数；内容与 sha256 对得上 ----------

    @Test
    @DisplayName("① 生成成功即落库：行数 == 产出文件数，内容原样、sha256 == 内容字节的 sha256")
    void generatedFilesArePersistedWithExactContent() {
        Requirement req = requirement("persist");
        Repo repo = repo("persist-repo");
        story(req, "转账");
        link(req.getId(), repo.getId());
        // 故意不绑个人凭据 → 身份解析 fail-closed（路径C 的真实形状），流程停在生成之后
        mockAi(List.of(file(PATH_A, CONTENT_A, "CREATE"), file(PATH_B, CONTENT_B, "CREATE")));

        assertThrows(IdentityUnresolvedException.class,
                () -> coordinator.run(req.getId(), List.of(repo.getId()), leader().getId(), "张开发"));

        CodeGenTask task = latestTask(req.getId());
        List<CodeGenFile> rows = fileRepository.findByTaskIdOrderByFilePathAsc(task.getId());

        assertEquals(2, rows.size(), "生成了 2 个文件，库里就该有 2 行");
        // 顺序稳定 = 按路径字典序（Controller < Service），导出与对账都依赖它
        assertEquals(List.of(PATH_B, PATH_A), rows.stream().map(CodeGenFile::getFilePath).toList(),
                "按路径排序：导出与对账都要求顺序稳定");
        CodeGenFile a = byPath(rows, PATH_A);
        CodeGenFile b = byPath(rows, PATH_B);
        assertEquals(CONTENT_A, a.getContent(), "内容必须原样，不能存 diff、不能存摘要");
        assertEquals(sha256Hex(CONTENT_A), a.getSha256(),
                "sha256 用测试自己算的值去比（复用被测实现等于自己证明自己）");
        assertEquals(sha256Hex(CONTENT_B), b.getSha256());
        assertEquals(task.getId(), a.getTaskId());
        assertNotNull(a.getCreatedAt());
        assertTrue(a.hasContent());
    }

    // ---------- 判据②：重复生成覆盖，不追加 ----------

    @Test
    @DisplayName("② 同一任务重新生成 → 覆盖（行数不变、内容是最新一版），不追加")
    void regeneratingReplacesInsteadOfAppending() {
        Long taskId = idGenerator.nextId();
        store.saveForTask(taskId, List.of(
                artifact(PATH_A, "v1 内容\n", "CREATE"),
                artifact(PATH_B, "v1 内容\n", "CREATE")));
        assertEquals(2, fileRepository.countByTaskId(taskId));

        // 第二版：A 内容变了、B 还在、C 是新增
        store.saveForTask(taskId, List.of(
                artifact(PATH_A, "v2 内容\n", "UPDATE"),
                artifact(PATH_B, "v1 内容\n", "CREATE"),
                artifact("src/main/java/com/bank/gen/Extra.java", "v2 新增\n", "CREATE")));

        List<CodeGenFile> rows = fileRepository.findByTaskIdOrderByFilePathAsc(taskId);
        assertEquals(3, rows.size(), "第二版 3 个文件，不能变成 5 行");
        CodeGenFile a = rows.stream().filter(r -> PATH_A.equals(r.getFilePath())).findFirst().orElseThrow();
        assertEquals("v2 内容\n", a.getContent(), "同一 task+path 只能有一行，且是最新内容");
        assertEquals(sha256Hex("v2 内容\n"), a.getSha256());
        assertEquals("update", a.getChangeHint(), "归一成小写动词（与提交链路同一套词）");
    }

    // ---------- 判据③：二进制明确拒绝，不静默跳过 ----------

    @Test
    @DisplayName("③ 疑似二进制 → 照实落一行 BINARY_UNSUPPORTED（content 为空），不静默跳过")
    void binaryContentIsRecordedNotSkipped() {
        Long taskId = idGenerator.nextId();
        String binary = "GIF89a\u0000\u0001\u0002binary";
        store.saveForTask(taskId, List.of(
                artifact(PATH_A, CONTENT_A, "CREATE"),
                artifact("assets/logo.png", binary, "CREATE")));

        List<CodeGenFile> rows = fileRepository.findByTaskIdOrderByFilePathAsc(taskId);
        assertEquals(2, rows.size(), "拒存内容 ≠ 不记录：少一行会让导出包悄悄少一个文件");
        CodeGenFile png = rows.stream().filter(r -> "assets/logo.png".equals(r.getFilePath()))
                .findFirst().orElseThrow();
        assertEquals(GeneratedFileStore.BINARY_UNSUPPORTED, png.getChangeHint());
        assertNull(png.getContent(), "二进制内容不落库");
        assertNull(png.getSha256());
        assertFalse(png.hasContent(), "导出/对账要先看这个标志，别把「没有内容」当「空文件」");
    }

    // ---------- 判据④：change_hint 记模型声明，删除项无内容 ----------

    @Test
    @DisplayName("④ change_hint 记模型声明的变化类型；删除项没有内容也不报错")
    void changeHintRecordsDeclaredType() {
        Long taskId = idGenerator.nextId();
        store.saveForTask(taskId, List.of(
                artifact("a/New.java", "class New {}\n", "CREATE"),
                artifact("a/Old.java", "class Old {}\n", "MODIFY"),
                artifact("a/Gone.java", null, "DELETE")));

        List<CodeGenFile> rows = fileRepository.findByTaskIdOrderByFilePathAsc(taskId);
        assertEquals(3, rows.size());
        assertEquals("create", hintOf(rows, "a/New.java"));
        assertEquals("update", hintOf(rows, "a/Old.java"), "MODIFY 归一到 update（与提交链路同一套词）");
        assertEquals("delete", hintOf(rows, "a/Gone.java"));
        CodeGenFile gone = rows.stream().filter(r -> "a/Gone.java".equals(r.getFilePath())).findFirst().orElseThrow();
        assertNull(gone.getContent(), "删除项没有内容");
        assertNull(gone.getSha256());
    }

    // ---------- 判据⑤：外层事务回滚之后，产物仍在（REQUIRES_NEW 的目的，不是副作用） ----------

    /**
     * 这是①–④ 都看不见的那条判据。
     *
     * <p>①–④ 直接调 {@code coordinator.run(...)}，<b>没有外层事务</b>，所以 {@code REQUIRED} 在那里
     * 照样能提交——它证明的是「保存能跑通」，不是「阻断之后产物还在」。而真实入口
     * {@code CrossRepoCoordinator.submitCrossRepo} 带 {@code @Transactional}，并在同一线程里调
     * {@code run(...)}：④ 身份解析 fail-closed 抛出 → 外层回滚 → 用 {@code REQUIRED} 时产物一起消失，
     * 而那恰恰是路径C 唯一需要补丁包的场景。</p>
     *
     * <p>所以这里用<b>忠实形状</b>（真的走统一提交入口），而不用 {@code TransactionTemplate} 把
     * {@code run} 包起来假装——判据是「外层事务回滚之后产物仍在」，形状不对就是在测另一件事。</p>
     *
     * <p>注：外层回滚会把任务行一起带走（它也写在那个事务里），因此这里只能按<b>路径</b>去找产物，
     * 不能按 task_id。产物行指向一个已回滚的 task_id 是这条路径的已知形态——V42 因此不建外键。</p>
     */
    @Test
    @DisplayName("⑤ 统一提交入口（外层带事务）被身份阻断回滚后，产物仍在 —— REQUIRES_NEW 的直接判据")
    void artifactsSurviveOuterRollbackOnUnifiedSubmit() {
        Requirement req = requirement("rollback");
        Repo repo = repo("rollback-repo");
        story(req, "跨仓统一提交");
        link(req.getId(), repo.getId());
        // 不绑个人凭据 → ④ fail-closed 阻断；生成已经完成，产物已经该在库里了
        mockAi(List.of(file(ROLLBACK_PATH, ROLLBACK_CONTENT, "CREATE")));
        User operator = leader();

        assertThrows(IdentityUnresolvedException.class,
                () -> crossRepoCoordinator.submitCrossRepo(req.getId(), List.of(repo.getId()),
                        CodeGenMode.PLATFORM, null, operator.getId(), "张开发"),
                "路径C 的形状就是「生成成功、身份阻断」；这里不抛就说明根本没走到阻断点，用例失去意义");

        List<CodeGenFile> rows = fileRepository.findAll().stream()
                .filter(r -> ROLLBACK_PATH.equals(r.getFilePath()))
                .toList();

        assertEquals(1, rows.size(),
                "外层事务已经回滚，产物行必须还在。这里是 0 行 = saveForTask 退回了 REQUIRED"
                        + "（跟着 submitCrossRepo 的事务一起滚了），路径C 在统一提交入口下就是空库");
        CodeGenFile row = rows.get(0);
        assertEquals(ROLLBACK_CONTENT, row.getContent(), "内容必须与生成的一致（不是占位行）");
        assertEquals(sha256Hex(ROLLBACK_CONTENT), row.getSha256(),
                "sha256 用测试自己算的值去比");
        assertNotNull(row.getTaskId());
    }

    // ==================== 脚手架 ====================
    private CodeGenFile byPath(List<CodeGenFile> rows, String path) {
        return rows.stream().filter(r -> path.equals(r.getFilePath())).findFirst().orElseThrow();
    }

    private String hintOf(List<CodeGenFile> rows, String path) {
        return rows.stream().filter(r -> path.equals(r.getFilePath())).findFirst().orElseThrow().getChangeHint();
    }

    private PlatformGenCoordinator.GenArtifact artifact(String path, String content, String changeType) {
        return new PlatformGenCoordinator.GenArtifact(path, "Gen", content, false, changeType);
    }

    /** 独立实现：不复用被测类的 sha256，避免「自己证明自己」。 */
    private static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void mockAi(List<Map<String, Object>> files) {
        AiRunMeta meta = new AiRunMeta(9_900_001L, AiMode.REAL, MODEL, "code_generate", "3.2.0",
                120L, 1000, 2000, "stop", Instant.now(), null);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(AiResult.of(files, meta));
    }

    private Map<String, Object> file(String path, String content, String changeType) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fileName", path);
        m.put("content", content);
        m.put("changeType", changeType);
        return m;
    }

    private CodeGenTask latestTask(Long requirementId) {
        List<CodeGenTask> tasks = new ArrayList<>(codeGenTaskRepository.findByRequirementId(requirementId));
        return tasks.stream().max((a, b) -> a.getId().compareTo(b.getId()))
                .orElseThrow(() -> new AssertionError("失败也要留下任务行"));
    }

    private User leader() {
        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail("bundle-leader@abc-bank.com");
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef(null);
        return userRepository.save(dev);
    }

    private Repo repo(String key) {
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, null));
    }

    private Requirement requirement(String tag) {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-FILE-" + tag + "-" + r.getId());
        r.setTitle("产物落库需求 " + tag);
        r.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    private UserStory story(Requirement req, String title) {
        UserStory s = new UserStory();
        s.setId(idGenerator.nextId());
        s.setCode("STORY-" + req.getId() + "-" + (userStoryRepository.findByRequirementId(req.getId()).size() + 1));
        s.setRequirementId(req.getId());
        s.setTitle(title);
        s.setDescription(title + "的描述");
        s.setStoryPoint(3);
        s.setStoryPointSource("AI_ESTIMATED");
        s.setPriority(3);
        s.setSource(SourceEnum.AI_GENERATED);
        s.setVersion(1);
        s.setActive(true);
        s.setCreatedAt(Instant.now());
        s.setUpdatedAt(Instant.now());
        return userStoryRepository.save(s);
    }

    private void link(Long requirementId, Long repoId) {
        ReqRepoLink link = new ReqRepoLink();
        link.setId(idGenerator.nextId());
        link.setRequirementId(requirementId);
        link.setRepoId(repoId);
        link.setSource(LinkSource.MANUAL);
        link.setCreatedAt(Instant.now());
        link.setUpdatedAt(Instant.now());
        reqRepoLinkRepository.save(link);
    }
}
