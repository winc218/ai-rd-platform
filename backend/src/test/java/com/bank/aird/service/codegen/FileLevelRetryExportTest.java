package com.bank.aird.service.codegen;

import com.bank.aird.ai.AiGateway;
import com.bank.aird.ai.AiMode;
import com.bank.aird.ai.AiResult;
import com.bank.aird.ai.AiRunMeta;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.codegen.FileRetryRequest;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenFile;
import com.bank.aird.entity.Repo;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.RepoType;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenFileRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.identity.RepoReadTokenResolver;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

/**
 * <b>端到端证据</b>（AC4 的另一半 + AC5 的另一半）：重做完立刻导出补丁包，包里的东西对不对。
 *
 * <p><b>为什么要有这个类，库内断言不够吗</b>：库对了不等于包对了。中间还有"读哪一行、
 * 拼哪个 entry、写哪份字节"三处可以错，而这三处错了以后<b>对账抓不到</b>——对账比的是
 * 库 vs 分支，包根本不在那条链上。所以必须真的调 {@code PatchBundleService.export}、真的解 zip。</p>
 *
 * <h3>两条断言为什么必须分开成两个方法，不能合成一条</h3>
 * <ul>
 *   <li>{@link #j04aBundleEntrySetEqualsPathSetBeforeRetry()} 管的是<b>集合</b>：
 *       导出少一个/多一个 entry → 用户拿到一棵缺文件（或多文件）的树，一路没有任何地方会说；</li>
 *   <li>{@link #j04bBundleEntrySha256MatchesDatabaseRow()} 管的是<b>值</b>：
 *       集合对、内容却是旧的那一版（导出时取了错的行）→ 只有它抓得到。</li>
 * </ul>
 * <p>红的时侯查的地方完全不同：前者去查"清单怎么来的"，后者去查"字节怎么取的"。合成一条会让人查错地方。</p>
 *
 * <p><b>为什么单独成类</b>：{@code export} 还要 {@code RepoReadAccess.requireToken} 与
 * {@code assertBaseResolved}（stub 基线读取），这些前置若塞进服务层用例，每条都得带一遍——
 * 要么整体变慢，要么有人为了快把它注释掉。而<b>"要跳过的测试"最终一定会被跳过</b>。</p>
 */
@SpringBootTest
class FileLevelRetryExportTest {

    private static final String BASE_SHA = "base1234567890base1234567890base12345678";
    private static final String PATH_A = "src/main/java/com/bank/gen/AlphaService.java";
    private static final String PATH_B = "src/main/java/com/bank/gen/BetaService.java";
    private static final String PATH_C = "src/main/java/com/bank/gen/GammaService.java";

    private static final String CONTENT_A = "package com.bank.gen;\n\npublic class AlphaService {\n    void a() {}\n}\n";
    private static final String CONTENT_B = "package com.bank.gen;\n\npublic class BetaService {\n    void b() {}\n}\n";
    private static final String CONTENT_C = "package com.bank.gen;\n\npublic class GammaService {\n    void c() {}\n}\n";

    @Autowired
    private FileLevelRetryService service;
    @Autowired
    private PatchBundleService patchBundleService;
    @Autowired
    private GeneratedFileStore store;
    @Autowired
    private RepoService repoService;
    @Autowired
    private CodeGenFileRepository fileRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private IdGenerator idGenerator;

    @MockBean
    private AiGateway aiGateway;

    @SpyBean
    private GitLabSyncService gitLabSyncService;
    /** 导出前先要读凭据；测试环境没有全局 Token，给个固定值（本类测的是包的内容）。 */
    @SpyBean
    private RepoReadTokenResolver tokenResolver;

    private FileRetryFixtures fixtures;

    @BeforeEach
    void stubReadPaths() {
        fixtures = new FileRetryFixtures(idGenerator, requirementRepository, userStoryRepository,
                codeGenTaskRepository, store);
        doReturn("test-read-token").when(tokenResolver).requireToken(any(), any(), anyString());
        doReturn(new GitLabApiClient.CommitInfo(true, BASE_SHA, "张开发", "x@abc-bank.com",
                "张开发", "x@abc-bank.com", "feat: x", 1, List.of()))
                .when(gitLabSyncService).getCommit(any(), anyString(), any());
        // 三条路径在基线里都不存在 → 都按新增生成补丁（本类不验 diff 形状，只验集合与 sha256）
        for (String path : List.of(PATH_A, PATH_B, PATH_C)) {
            doReturn(null).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(path), any());
        }
    }

    // ---------- J04① / AC4 ----------

    @Test
    @DisplayName("J04① 包内 files/ 的 entry 集合 == 重做前的路径集合（不解成'导出成功就行'）")
    void j04aBundleEntrySetEqualsPathSetBeforeRetry() throws IOException {
        Fixture f = fixture("j04a");
        Set<String> pathsBefore = pathSet(f.taskId());
        assertEquals(Set.of(PATH_A, PATH_B, PATH_C), pathsBefore);

        retryBeta(f, CONTENT_B + "\n// 重做一次\n");

        Map<String, byte[]> zip = unzip(patchBundleService.export(f.taskId(), 7L, "张开发").zip());
        Set<String> entries = new LinkedHashSet<>();
        for (String name : zip.keySet()) {
            if (name.startsWith("files/")) {
                entries.add(name.substring("files/".length()));
            }
        }

        assertEquals(pathsBefore, entries,
                "包内 entry 集合必须严格等于重做前的路径集合。"
                        + "少一个 → 人拿到一棵缺文件的树，导出照常成功、一路没人会说，"
                        + "直到 git apply 之后回查才判缺失，那时 commit 已经推上去了");
        assertFalse(entries.contains("src/main/java/com/bank/gen/ModelInvented.java"));
    }

    // ---------- J04② / AC5 ----------

    @Test
    @DisplayName("J04② 包内每个 entry 的 sha256 == 库内该路径的 sha256（被重做的那条必须是新内容）")
    void j04bBundleEntrySha256MatchesDatabaseRow() throws IOException {
        Fixture f = fixture("j04b");
        String newB = CONTENT_B + "\n// 重做一次\n";
        retryBeta(f, newB);

        Map<String, byte[]> zip = unzip(patchBundleService.export(f.taskId(), 7L, "张开发").zip());
        Map<String, CodeGenFile> rows = new LinkedHashMap<>();
        for (CodeGenFile row : fileRepository.findByTaskIdOrderByFilePathAsc(f.taskId())) {
            rows.put(row.getFilePath(), row);
        }

        for (String path : List.of(PATH_A, PATH_B, PATH_C)) {
            byte[] packed = zip.get("files/" + path);
            assertNotNull(packed, "包里缺 " + path);
            assertEquals(rows.get(path).getSha256(), sha256Hex(packed),
                    "包内 " + path + " 的 sha256 与库内不一致：对账比的是库 vs 分支，抓不到导出取错行这种错");
        }

        // 被重做的那条必须是**新**内容（不然上面那条在全用旧行时也会绿）
        assertEquals(FileRetryFixtures.sha256Hex(newB), rows.get(PATH_B).getSha256());
        assertNotEquals(FileRetryFixtures.sha256Hex(CONTENT_B), sha256Hex(zip.get("files/" + PATH_B)));
        assertEquals(newB, new String(zip.get("files/" + PATH_B), StandardCharsets.UTF_8));
        assertRowContent(rows.get(PATH_A), CONTENT_A);
        assertRowContent(rows.get(PATH_C), CONTENT_C);
    }

    // ==================== 脚手架 ====================

    private record Fixture(Long taskId, Long requirementId) {
    }

    private Fixture fixture(String tag) {
        Repo repo = repoService.create(new RepoCreateRequest("仓库" + tag, "file-retry-" + tag + "-" + idGenerator.nextId(),
                "http://gitlab.intra/x/" + tag + ".git", null, "main", "职责" + tag,
                "Java17", RepoType.BACKEND, "TOKEN", null, null));
        FileRetryFixtures.Seeded seeded = fixtures.task(repo.getId(), tag, CodeGenStatus.GENERATED, 0, List.of(
                FileRetryFixtures.artifact(PATH_A, CONTENT_A, "CREATE"),
                FileRetryFixtures.artifact(PATH_B, CONTENT_B, "MODIFY"),
                FileRetryFixtures.artifact(PATH_C, CONTENT_C, "CREATE")));

        // 补丁包要基线：给任务钉死 baseRef / baseSha（真实任务由 PlatformGenCoordinator 写入）
        var task = codeGenTaskRepository.findById(seeded.taskId()).orElseThrow();
        task.setBaseRef("main");
        task.setBaseSha(BASE_SHA);
        codeGenTaskRepository.save(task);
        return new Fixture(seeded.taskId(), seeded.requirementId());
    }

    private void retryBeta(Fixture f, String newB) {
        Map<String, Object> file = new LinkedHashMap<>();
        file.put("fileName", PATH_B);
        file.put("content", newB);
        file.put("changeType", "MODIFY");
        AiRunMeta meta = new AiRunMeta(9_900_005L, AiMode.REAL, "test-model", "code_generate", "3.2.0",
                120L, 1000, 2000, "stop", Instant.now(), null);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(AiResult.of(List.of(file), meta));

        service.retryFiles(f.taskId(), 7L, "张开发", new FileRetryRequest(List.of(PATH_B), null, null));
    }

    private Set<String> pathSet(Long taskId) {
        Set<String> out = new LinkedHashSet<>();
        for (CodeGenFile row : fileRepository.findByTaskIdOrderByFilePathAsc(taskId)) {
            out.add(row.getFilePath());
        }
        return out;
    }

    private void assertRowContent(CodeGenFile row, String expectedContent) {
        assertEquals(expectedContent, row.getContent(), row.getFilePath() + " 不该被改");
        assertEquals(FileRetryFixtures.sha256Hex(expectedContent), row.getSha256(),
                row.getFilePath() + " 的 sha256 不该被改");
    }

    private static Map<String, byte[]> unzip(byte[] zip) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                out.put(entry.getName(), zis.readAllBytes());
            }
        }
        assertTrue(out.size() > 0, "zip 是空的");
        return out;
    }

    /** 独立实现的 SHA-256（不复用被测类的哈希方法）。 */
    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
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
