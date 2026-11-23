package com.bank.aird.infra;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitHubConfig;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GitHub 的 commit 查询（{@code GET /repos/{owner}/{repo}/commits/{sha}}）。
 *
 * <p><b>为什么需要它</b>：模式B（开发人员在本地 push，平台回查放行）的判定链是
 * {@code verifyBranchAndCommit} → {@code passed = branchExists && commitExists && changedCount > 0}。
 * 在 GitHub 仓库上 {@code commitExists} 曾恒为 {@code false}（该能力未接入，返回空壳），
 * 于是这条链路在 GitHub 上永远只会阻断、不会误放——fail-closed 没错，但功能等于不存在。</p>
 *
 * <p><b>本类要钉死的口径</b>：</p>
 * <ol>
 *   <li>解析出 author / committer / changedFileCount / parents，供回查与将来 compare 使用；</li>
 *   <li><b>404 落 {@code exists=false} 而不是抛错</b>——「这个 commit 不存在」是回查的正常结论；</li>
 *   <li><b>401/403 与 5xx 必须抛错</b>——那是「查不了」，不能被当成「查过了不存在」。
 *       把「查不了」降级成 {@code exists=false}，看似仍是阻断，实则把鉴权故障伪装成业务结论；</li>
 *   <li>Mock 模式下提交过的 commit 必须查得到（否则本地与 E2E 上模式B 依旧走不通）。</li>
 * </ol>
 */
class GitHubApiClientCommitLookupTest {

    private static final String REPO = "winc218/ai-rd-e2e-trial-20261109";
    private static final String SHA = "abc123def4567890abc123def4567890abc12345";

    private HttpServer server;
    private GitHubApiClient client;
    private final List<String> requests = new ArrayList<>();
    private final Map<String, String> responses = new ConcurrentHashMap<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();

        GitHubConfig config = new GitHubConfig();
        config.setMock(false);
        config.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
        config.setToken("token-from-config");
        client = new GitHubApiClient(config);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        exchange.getRequestBody().readAllBytes();
        requests.add(method + " " + path);

        String canned = responses.get(method + " " + path);
        int status = 200;
        if (canned == null) {
            status = 404;
            canned = "{\"message\":\"Not Found\"}";
        } else if (canned.startsWith("STATUS:")) {
            int idx = canned.indexOf(':', 7);
            status = Integer.parseInt(canned.substring(7, idx));
            canned = canned.substring(idx + 1);
        }
        byte[] out = canned.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, out.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(out);
        }
    }

    private void respondStatus(String method, String path, int status, String body) {
        responses.put(method + " " + path, "STATUS:" + status + ":" + body);
    }

    private void respond(String method, String path, String body) {
        responses.put(method + " " + path, body);
    }

    /** 一份贴近 GitHub 真实回包的最小样本（只保留本类要用的字段）。 */
    private static String commitJson() {
        return """
                {
                  "sha": "%s",
                  "commit": {
                    "author": {"name": "张开发", "email": "zhang@bank.com"},
                    "committer": {"name": "张开发", "email": "zhang@bank.com"},
                    "message": "feat: 生成产物",
                    "tree": {"sha": "treesha111"}
                  },
                  "parents": [{"sha": "parentsha111"}],
                  "files": [
                    {"filename": "src/main/java/A.java", "status": "added"},
                    {"filename": "src/main/java/B.java", "status": "added"},
                    {"filename": "src/main/java/C.java", "status": "modified"}
                  ]
                }
                """.formatted(SHA);
    }

    // ---------- 协议：正常解析 ----------

    @Test
    void parsesAuthorCommitterFileCountAndParents() {
        respond("GET", "/repos/" + REPO + "/commits/" + SHA, commitJson());

        GitLabApiClient.CommitInfo info = client.getCommit(REPO, SHA, "pat");

        assertTrue(info.exists(), "查得到就必须是 exists=true，否则回查链路永远阻断");
        assertEquals(SHA, info.sha());
        assertEquals("张开发", info.authorName());
        assertEquals("zhang@bank.com", info.authorEmail());
        assertEquals("张开发", info.committerName());
        assertEquals("zhang@bank.com", info.committerEmail());
        assertEquals("feat: 生成产物", info.message());
        assertEquals(3, info.changedFileCount(), "changedFileCount 取 files[] 的条数，回查靠它判「非空 diff」");
        assertEquals(3, info.changedFiles().size(), "文件路径也要带上，审计要用");
        assertEquals("src/main/java/A.java", info.changedFiles().get(0));
        assertEquals(List.of("parentsha111"), info.parents(),
                "parents 本轮不参与判定，但必须解析出来——将来判「报告 commit 在代码之后」要拓扑关系");
    }

    // ---------- 协议：失败语义 ----------

    @Test
    void commitNotFoundReturnsExistsFalseInsteadOfThrowing() {
        respondStatus("GET", "/repos/" + REPO + "/commits/" + SHA, 404, "{\"message\":\"Not Found\"}");

        GitLabApiClient.CommitInfo info = client.getCommit(REPO, SHA, "pat");

        assertFalse(info.exists(), "commit 不存在是回查的正常结论，不是故障");
        assertEquals(SHA, info.sha(), "回填查询用的 sha，便于上层日志定位");
        assertEquals(0, info.changedFileCount());
        assertTrue(info.parents() == null || info.parents().isEmpty());
    }

    @Test
    void unauthorizedThrowsBecauseUnableToReadIsNotTheSameAsNotFound() {
        respondStatus("GET", "/repos/" + REPO + "/commits/" + SHA, 401, "{\"message\":\"Bad credentials\"}");

        BusinessException e = assertThrows(BusinessException.class,
                () -> client.getCommit(REPO, SHA, "pat"));
        assertEquals(403, e.getCode(), "鉴权失败映射 403；绝不能退化成 exists=false 让人以为「这个 commit 不存在」");
    }

    @Test
    void serverErrorThrows() {
        respondStatus("GET", "/repos/" + REPO + "/commits/" + SHA, 500, "{\"message\":\"boom\"}");

        BusinessException e = assertThrows(BusinessException.class,
                () -> client.getCommit(REPO, SHA, "pat"));
        assertEquals(500, e.getCode());
    }

    // ---------- Mock 模式 ----------

    @Test
    void mockModeCanLookUpACommitItJustCommitted() {
        GitHubApiClient mockClient = new GitHubApiClient(new GitHubConfig());
        assertTrue(mockClient.isMock(), "开发环境默认 Mock 模式");

        mockClient.createBranch(REPO, "feature/REQ-1", "main", null);
        CommitPublisher.CommitResult commit = mockClient.commitFiles(REPO, "feature/REQ-1", "feat: 生成",
                List.of(new CommitPublisher.FileBlob("create", "src/A.java", "class A {}")),
                new CommitPublisher.GitAuthor("张开发", "zhang@bank.com"), null);
        assertNotNull(commit.sha());

        GitLabApiClient.CommitInfo info = mockClient.getCommit(REPO, commit.sha(), null);

        assertTrue(info.exists(), "Mock 模式必须能查到刚提交的 commit，否则本地/E2E 上模式B 走不通");
        assertEquals(commit.sha(), info.sha());
        assertEquals("张开发", info.authorName());
        assertEquals("zhang@bank.com", info.authorEmail());
        assertEquals(1, info.changedFileCount());
    }

    @Test
    void mockModeUnknownCommitIsNotFound() {
        GitHubApiClient mockClient = new GitHubApiClient(new GitHubConfig());
        assertFalse(mockClient.getCommit(REPO, "no-such-sha", null).exists());
    }

    // ---------- 基线比较（V37）：GitHub 侧同口径 ----------

    /**
     * GitHub 的 compare 回包把差异放在 {@code files[].filename} 里（不是 {@code diffs}）。
     *
     * <p>两个平台的字段名不同，读错就会「永远 0 个差异」——所有分支都判不过，
     * 而界面上一切正常。这类错误只能靠真实回包形状钉住。</p>
     */
    @Test
    void compareReadsFilesArray() {
        String base = "base1111222233334444555566667777888899990000";
        String head = "head1111222233334444555566667777888899990000";
        respond("GET", "/repos/" + REPO + "/compare/" + base + "..." + head, """
                {
                  "status": "ahead",
                  "ahead_by": 1,
                  "files": [
                    {"filename": "src/main/java/A.java", "status": "added"},
                    {"filename": "src/main/java/B.java", "status": "modified"},
                    {"filename": "src/main/java/C.java", "status": "removed"}
                  ]
                }
                """);

        GitLabApiClient.CompareInfo info = client.compare(REPO, base, head, "token-from-config");

        assertTrue(info.known(), "正常回包应为已知：" + info.error());
        assertEquals(3, info.count(), "必须读 files[].filename 的条数");
        assertEquals(List.of("src/main/java/A.java", "src/main/java/B.java", "src/main/java/C.java"),
                info.changedFiles());
        assertTrue(requests.stream().anyMatch(r -> r.contains("/compare/" + base + "..." + head)),
                "必须打 GitHub compare 端点：" + requests);
    }

    @Test
    void compareFailureIsUnknownNotZero() {
        String base = "baseaaaabbbbccccddddeeeeffff00001111222233";
        String head = "headaaaabbbbccccddddeeeeffff0000111122223344";
        respondStatus("GET", "/repos/" + REPO + "/compare/" + base + "..." + head, 500,
                "{\"message\":\"Server Error\"}");

        GitLabApiClient.CompareInfo info = client.compare(REPO, base, head, "token-from-config");

        assertFalse(info.known(), "读失败必须落成未知，不许当成「0 个差异」");
        assertNotNull(info.error());
    }

    @Test
    void mockCompareMustBeSeededExplicitly() {
        GitHubApiClient mockClient = new GitHubApiClient(new GitHubConfig());
        String base = "base-sha-in-mock";
        String head = "head-sha-in-mock";

        // 没播种 → 未知（不默认成「没有差异」：那会把「忘了播种」测成「确实没差异」）
        assertFalse(mockClient.compare(REPO, base, head, null).known(),
                "未播种的比较必须落成未知");

        mockClient.simulateMockCompare(REPO, base, head, List.of("src/A.java", "src/B.java"));
        GitLabApiClient.CompareInfo seeded = mockClient.compare(REPO, base, head, null);
        assertTrue(seeded.known());
        assertEquals(2, seeded.count());

        mockClient.simulateMockCompareFailure(REPO, base, head, "模拟 500");
        assertFalse(mockClient.compare(REPO, base, head, null).known(), "注入失败后必须变成未知");
    }
}
