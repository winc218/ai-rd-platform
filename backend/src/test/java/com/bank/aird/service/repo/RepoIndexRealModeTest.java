package com.bank.aird.service.repo;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.GitHubConfig;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.config.RepoRetrievalConfig;
import com.bank.aird.config.StorageService;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoMemoryChunk;
import com.bank.aird.entity.RepoMemoryIndex;
import com.bank.aird.entity.User;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.enums.IndexStatus;
import com.bank.aird.enums.RepoType;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.RepoMemoryChangeLogRepository;
import com.bank.aird.repository.RepoMemoryChunkRepository;
import com.bank.aird.repository.RepoMemoryIndexRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.identity.GitCredentialService;
import com.bank.aird.service.identity.RepoReadTokenResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 代码索引链路的三处「假数据」回归：样例树、匿名请求、{@code HEAD} 占位符。
 *
 * <p>这三条都不是推测，是实测出来的：</p>
 * <ol>
 *   <li><b>索引永远是样例工程</b>：{@code app.repo.index.mock} 默认 {@code true}，而
 *       {@code sourceTree} 原来写的是 {@code indexMock || gitLabConfig.isMock()}。于是接入真实
 *       GitLab 后，任何仓库（含指向<b>不存在项目</b>的）都能「索引成功」，返回内置的
 *       {@code com.bank.order.pay} 样例——界面全绿，数据全假。</li>
 *   <li><b>索引不带凭据</b>：{@code getProjectArchive(..., null)} / {@code getBranch(..., null)}，
 *       私有仓库一律 404，而 404 会被读成「项目路径配错了」。</li>
 *   <li><b>commit 写成字面量 {@code HEAD}</b>：解析失败就 {@code return "HEAD"}，
 *       库里留下 {@code commitSha="HEAD"}、{@code status=INDEXED} 的假记录。</li>
 * </ol>
 *
 * <p><b>为什么手工构造 {@link RepoIndexService}</b>：需要逐条控制 {@code index.mock}、
 * GitLab/GitHub 的 mock 开关与 API 客户端返回值。改共享 Bean 的字段会污染同一 Spring 上下文里的
 * 其它用例（它们仍在演示链路下），这里改为每条用例 new 一个实例 —— 与
 * {@code GitIdentityValidatorTest} 手工构造被测对象的做法一致。</p>
 */
@SpringBootTest
@Transactional
class RepoIndexRealModeTest {

    private static final String REF = "idx-real";
    private static final String SHA = "9f1c2d3e4b5a6c7d8e9f00112233445566778899";
    private static final String PERSONAL_TOKEN = "glpat-personal-1";
    private static final String GLOBAL_TOKEN = "global-token-1";

    @Autowired
    private RepoService repoService;
    @Autowired
    private RepoMemoryIndexRepository indexRepository;
    @Autowired
    private RepoMemoryChunkRepository chunkRepository;
    @Autowired
    private RepoMemoryChangeLogRepository changeLogRepository;
    @Autowired
    private StorageService storageService;
    @Autowired
    private RepoRetrievalConfig retrievalConfig;
    @Autowired
    private RepoContextRetriever contextRetriever;
    @Autowired
    private AuditLogService auditLogService;
    @Autowired
    private IdGenerator idGenerator;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private GitCredentialService gitCredentialService;
    @Autowired
    private ObjectProvider<GitCredentialService> credentialProvider;

    private GitLabConfig gitLabConfig;
    private GitHubConfig gitHubConfig;
    private GitLabApiClient gitLabApiClient;
    private RepoIndexService service;

    @BeforeEach
    void setUp() {
        // 本地实例，不动共享 Bean：真实模式 = API 客户端不再 mock
        gitLabConfig = new GitLabConfig();
        gitLabConfig.setMock(false);
        gitLabConfig.setToken("");
        gitHubConfig = new GitHubConfig();
        gitHubConfig.setMock(false);
        gitLabApiClient = mock(GitLabApiClient.class);
        service = newIndexService(mock(GitHubApiClient.class));
    }

    private RepoIndexService newIndexService(GitHubApiClient gitHubApiClient) {
        RepoIndexService s = new RepoIndexService(repoService, indexRepository, chunkRepository,
                changeLogRepository, storageService, gitLabApiClient, gitHubApiClient,
                gitLabConfig, gitHubConfig, retrievalConfig, contextRetriever, auditLogService,
                idGenerator, new RepoReadTokenResolver(credentialProvider, gitLabConfig, gitHubConfig));
        ReflectionTestUtils.setField(s, "indexMock", false);
        return s;
    }

    private void indexMock(boolean on) {
        ReflectionTestUtils.setField(service, "indexMock", on);
    }

    private Repo createRepo(String key, String credentialRef) {
        Repo repo = repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17/SpringBoot3", RepoType.BACKEND, "TOKEN", credentialRef, null));
        return repo;
    }

    private User user() {
        User u = new User();
        u.setId(idGenerator.nextId());
        u.setUsername("idxuser-" + idGenerator.nextId());
        u.setPasswordHash("x");
        u.setName("索引操作人");
        u.setRole("DEVELOPER");
        u.setActive(true);
        u.setCreatedAt(Instant.now());
        u.setUpdatedAt(Instant.now());
        return userRepository.save(u);
    }

    /** 造一个只有两个文件的归档（与内置样例工程完全不重叠）。 */
    private byte[] archive(String helloPath, String helloContent) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (ZipOutputStream zos = new ZipOutputStream(out)) {
                // GitLab archive 形如 {project}-{ref}/{path}，顶层目录会被 stripTopDir 去掉
                for (Map.Entry<String, String> e : Map.of(helloPath, helloContent,
                        "README.md", "# real-project\n真实仓库的说明").entrySet()) {
                    zos.putNextEntry(new ZipEntry("real-main/" + e.getKey()));
                    zos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                    zos.closeEntry();
                }
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("构造测试归档失败", e);
        }
    }

    private List<String> indexedPaths(Repo repo) {
        return service.chunks(repo.getId()).stream().map(RepoMemoryChunk::getFilePath).toList();
    }

    // ---------- 判据 1：真实模式 + index.mock=true 不得返回样例树 ----------

    @Test
    void realModeIgnoresIndexMockAndNeverReturnsSampleTree() {
        indexMock(true);                         // 默认配置就是 true —— 不能因为它在就用样例
        gitLabConfig.setToken(GLOBAL_TOKEN);
        Repo repo = createRepo(REF, null);
        when(gitLabApiClient.getBranch(REF, "main", GLOBAL_TOKEN))
                .thenReturn(new GitLabApiClient.BranchInfo(true, "main", SHA));
        when(gitLabApiClient.getProjectArchive(REF, "main", "zip", GLOBAL_TOKEN))
                .thenReturn(archive("src/main/java/com/bank/demo/HelloService.java",
                        "package com.bank.demo;\n// 真实仓库里的服务\npublic class HelloService {\n}\n"));

        RepoMemoryIndex index = service.fullIndex(repo.getId());

        assertEquals(IndexStatus.INDEXED, index.getStatus());
        assertEquals(SHA, index.getCommitSha(), "索引锚点必须是分支的真实 sha");
        List<String> paths = indexedPaths(repo);
        assertTrue(paths.contains("src/main/java/com/bank/demo/HelloService.java"),
                "必须是归档里的文件，实际：" + paths);
        assertTrue(paths.stream().noneMatch(p -> p.contains("com/bank/order/")),
                "真实模式不得返回内置样例工程（com.bank.order.*）：" + paths);
        verify(gitLabApiClient).getProjectArchive(REF, "main", "zip", GLOBAL_TOKEN);
    }

    // ---------- 判据 2：真实模式 + 无可用凭据 → 失败且不落库 ----------

    @Test
    void realModeWithoutAnyCredentialFailsAndWritesNothing() {
        indexMock(false);
        Repo repo = createRepo(REF + "-nocred", null);   // 无 credentialRef，全局 token 为空，也没有个人凭据

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.fullIndex(repo.getId()));

        assertTrue(ex.getMessage().contains("凭据"),
                "错误信息必须指向「凭据」，否则会被读成「项目路径配错」：" + ex.getMessage());
        assertEquals(IndexStatus.NOT_INDEXED, service.indexStatus(repo.getId()).getStatus(),
                "失败不得留下 INDEXED 行");
        verifyNoInteractions(gitLabApiClient);   // 关键：没有静默的匿名请求
    }

    // ---------- 判据 3：真实模式 + 个人凭据 → 请求带上解密出来的那条 token ----------

    @Test
    void realModeUsesPersonalCredentialForReads() {
        indexMock(false);
        User operator = user();
        Repo repo = createRepo(REF + "-personal", null);
        // 通过正式入口绑定（落库的是密文），解析时必须解密出同一个明文
        gitCredentialService.bind(operator.getId(), repo.getId(), GitCredentialType.PAT,
                PERSONAL_TOKEN, null, null);

        when(gitLabApiClient.getBranch(REF + "-personal", "main", PERSONAL_TOKEN))
                .thenReturn(new GitLabApiClient.BranchInfo(true, "main", SHA));
        when(gitLabApiClient.getProjectArchive(REF + "-personal", "main", "zip", PERSONAL_TOKEN))
                .thenReturn(archive("src/main/java/com/bank/demo/HelloService.java",
                        "package com.bank.demo;\npublic class HelloService {\n}\n"));

        RepoMemoryIndex index = service.fullIndex(repo.getId(), operator.getId());

        assertEquals(SHA, index.getCommitSha());
        // 精确断言 token：若读取仍传 null（本轮要修的缺陷），这里会立刻红
        verify(gitLabApiClient).getBranch(REF + "-personal", "main", PERSONAL_TOKEN);
        verify(gitLabApiClient).getProjectArchive(REF + "-personal", "main", "zip", PERSONAL_TOKEN);
    }

    /** 个人凭据优先于全局 Token：两把钥匙都在时，用用户自己那把。 */
    @Test
    void personalCredentialWinsOverGlobalToken() {
        indexMock(false);
        gitLabConfig.setToken(GLOBAL_TOKEN);
        User operator = user();
        Repo repo = createRepo(REF + "-both", null);
        gitCredentialService.bind(operator.getId(), repo.getId(), GitCredentialType.PAT,
                PERSONAL_TOKEN, null, null);

        when(gitLabApiClient.getBranch(REF + "-both", "main", PERSONAL_TOKEN))
                .thenReturn(new GitLabApiClient.BranchInfo(true, "main", SHA));
        when(gitLabApiClient.getProjectArchive(REF + "-both", "main", "zip", PERSONAL_TOKEN))
                .thenReturn(archive("src/main/java/com/bank/demo/HelloService.java",
                        "package com.bank.demo;\npublic class HelloService {\n}\n"));

        service.fullIndex(repo.getId(), operator.getId());

        verify(gitLabApiClient).getProjectArchive(REF + "-both", "main", "zip", PERSONAL_TOKEN);
    }

    // ---------- 判据 4：分支不存在 / 查询异常 → 抛错，不产出 HEAD ----------

    @Test
    void missingBranchFailsWithBranchNameAndNeverWritesHead() {
        indexMock(false);
        gitLabConfig.setToken(GLOBAL_TOKEN);
        Repo repo = createRepo(REF + "-nobranch", "env:REPO_INDEX_TEST_TOKEN_UNSET");
        when(gitLabApiClient.getBranch(REF + "-nobranch", "main", GLOBAL_TOKEN))
                .thenReturn(new GitLabApiClient.BranchInfo(false, "main", null));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.fullIndex(repo.getId()));

        assertTrue(ex.getMessage().contains("main"), "错误信息要点名是哪个分支：" + ex.getMessage());
        assertFalse(ex.getMessage().contains("HEAD"), "不许再退回 HEAD 占位符：" + ex.getMessage());
        assertEquals(IndexStatus.NOT_INDEXED, service.indexStatus(repo.getId()).getStatus());
        assertNoHeadRow(repo.getId());
    }

    @Test
    void branchLookupExceptionFailsInsteadOfFallingBackToHead() {
        indexMock(false);
        gitLabConfig.setToken(GLOBAL_TOKEN);
        Repo repo = createRepo(REF + "-boom", null);
        when(gitLabApiClient.getBranch(REF + "-boom", "main", GLOBAL_TOKEN))
                .thenThrow(new RuntimeException("connect timeout"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.fullIndex(repo.getId()));

        assertTrue(ex.getMessage().contains("main"), "错误信息要带分支名：" + ex.getMessage());
        assertTrue(ex.getMessage().contains("connect timeout"), "要带上游原因，便于区分网络/权限问题：" + ex.getMessage());
        assertNoHeadRow(repo.getId());
    }

    private void assertNoHeadRow(Long repoId) {
        boolean hasHead = indexRepository.findAll().stream()
                .anyMatch(i -> repoId.equals(i.getRepoId()) && "HEAD".equalsIgnoreCase(i.getCommitSha()));
        assertFalse(hasHead, "库里不允许出现 commitSha=HEAD 的索引行");
    }

    // ---------- 判据 5：演示模式仍然给样例树（别把演示打死） ----------

    @Test
    void demoModeStillReturnsSampleTreeAndNeedsNoCredential() {
        gitLabConfig.setMock(true);   // 演示链路：客户端本身也是 mock
        indexMock(true);
        Repo repo = createRepo(REF + "-demo", null);

        RepoMemoryIndex index = service.fullIndex(repo.getId());

        assertEquals(IndexStatus.INDEXED, index.getStatus());
        assertTrue(index.getFileCount() >= 4, "演示模式应返回内置样例树，实际文件数 " + index.getFileCount());
        assertTrue(indexedPaths(repo).contains("README.md"), "样例树应被解析");
        verifyNoInteractions(gitLabApiClient);   // 演示模式不联网
        assertTrue(index.getCommitSha().startsWith("mock"), "演示模式的锚点应显式标为 mock：" + index.getCommitSha());
    }
}
