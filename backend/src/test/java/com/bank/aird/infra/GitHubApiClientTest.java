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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GitHub REST 客户端：Mock 模式全链路 + <b>真实 HTTP 协议</b>（用 JDK 自带 HttpServer 起一个假 GitHub）。
 *
 * <p><b>为什么用 JDK HttpServer 而不是 MockWebServer</b>：本项目硬约束「无外网也要能构建」，
 * 不为一个测试类下载新依赖；既有 {@code OpenAiCompatAiClientTest} 就是这么做的，此处沿用同一套路。</p>
 *
 * <p>这些用例要钉死的是 GitHub 与 GitLab 的<b>四处硬差异</b>，不是「代码能跑」：
 * 建分支必须先取 SHA、提交必须走 Git Data 三连（不能退化成一次一文件的 Contents API）、
 * MR 创建走 pulls、源码包走 zipball。</p>
 */
class GitHubApiClientTest {

    private HttpServer server;
    private GitHubApiClient client;
    /** 收到的请求（method + path + body），用于断言调用序列。 */
    private final List<String> requests = new ArrayList<>();
    private final Map<String, String> responses = new ConcurrentHashMap<>();
    /** 最后一次请求的 Authorization 头（用于证明凭据真的发上去了，且没漏进日志）。 */
    private volatile String lastAuthorization;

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
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
        requests.add(method + " " + path);

        String key = method + " " + path;
        String canned = responses.get(key);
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

    private void respond(String method, String path, String body) {
        responses.put(method + " " + path, body);
    }

    private void respondStatus(String method, String path, int status, String body) {
        responses.put(method + " " + path, "STATUS:" + status + ":" + body);
    }

    // ---------- Mock 模式 ----------

    @Test
    void mockModeRunsFullChainAndRecordsCalls() {
        GitHubConfig config = new GitHubConfig();
        GitHubApiClient mockClient = new GitHubApiClient(config);
        assertTrue(mockClient.isMock(), "开发环境默认 Mock 模式");

        String repo = "winc218/ai-rd-e2e-trial-20261109";
        String branch = "platform-selftest-20261114";

        GitLabApiClient.BranchInfo branchInfo = mockClient.createBranch(repo, branch, "main", null);
        assertTrue(branchInfo.exists());
        assertEquals(branch, branchInfo.name());
        assertNotNull(branchInfo.commitSha());

        CommitPublisher.CommitResult commit = mockClient.commitFiles(repo, branch, "feat: 生成",
                List.of(new CommitPublisher.FileBlob("create", "src/A.java", "class A {}")),
                new CommitPublisher.GitAuthor("张三", "zhangsan@bank.com"), null);
        assertNotNull(commit.sha());
        assertEquals(1, commit.fileCount());

        GitLabApiClient.BranchInfo head = mockClient.getBranch(repo, branch, null);
        assertTrue(head.exists());
        assertEquals(commit.sha(), head.commitSha(), "提交后分支头应前进到新 commit");

        GitLabApiClient.MrInfo mr = mockClient.createMergeRequest(repo, branch, "main", "标题", "描述", null);
        assertTrue(mr.exists());
        assertNotNull(mr.iid());

        byte[] archive = mockClient.getProjectArchive(repo, "main", "zip", null);
        assertTrue(archive.length > 4, "mock 源码包非空");

        assertFalse(mockClient.callLog().isEmpty());
    }

    @Test
    void mockBranchIsMissingBeforeCreation() {
        GitHubApiClient mockClient = new GitHubApiClient(new GitHubConfig());
        assertFalse(mockClient.getBranch("a/b", "no-such-branch", null).exists());
    }

    // ---------- 真实协议：建分支 ----------

    @Test
    void createBranchReadsBaseShaFirstThenCreatesRef() {
        String repo = "winc218/ai-rd-e2e-trial-20261109";
        respond("GET", "/repos/" + repo + "/git/ref/heads/main",
                "{\"ref\":\"refs/heads/main\",\"object\":{\"sha\":\"basesha111\"}}");
        respond("POST", "/repos/" + repo + "/git/refs",
                "{\"ref\":\"refs/heads/platform-selftest\",\"object\":{\"sha\":\"basesha111\"}}");

        GitLabApiClient.BranchInfo info = client.createBranch(repo, "platform-selftest", "main", "pat");

        assertTrue(info.exists());
        assertEquals("basesha111", info.commitSha());
        assertEquals(List.of("GET /repos/" + repo + "/git/ref/heads/main",
                "POST /repos/" + repo + "/git/refs"), requests,
                "GitHub 建分支必须先读基线 SHA 再建 ref（GitLab 一步即可，这里不能省读）");
    }

    @Test
    void createBranchFailsClosedWhenBaseMissing() {
        String repo = "a/b";
        BusinessException e = assertThrows(BusinessException.class,
                () -> client.createBranch(repo, "feature", "no-such-base", "pat"));
        assertEquals(404, e.getCode());
        assertTrue(e.getMessage().contains("基线分支不存在"), "缺基线必须明说，不能静默建出游离分支");
    }

    // ---------- 真实协议：提交（三连） ----------

    @Test
    void commitFilesUsesGitDataSequenceNotContentsApi() {
        String repo = "winc218/ai-rd-e2e-trial-20261109";
        respond("GET", "/repos/" + repo + "/git/ref/heads/platform-selftest",
                "{\"object\":{\"sha\":\"headsha222\"}}");
        respond("GET", "/repos/" + repo + "/git/commits/headsha222",
                "{\"sha\":\"headsha222\",\"tree\":{\"sha\":\"treesha333\"}}");
        respond("POST", "/repos/" + repo + "/git/trees",
                "{\"sha\":\"newtree444\"}");
        respond("POST", "/repos/" + repo + "/git/commits",
                "{\"sha\":\"newcommit555\",\"html_url\":\"https://github.com/" + repo + "/commit/newcommit555\"}");
        respond("PATCH", "/repos/" + repo + "/git/refs/heads/platform-selftest", "{}");

        CommitPublisher.CommitResult result = client.commitFiles(repo, "platform-selftest", "feat: 一批文件",
                List.of(new CommitPublisher.FileBlob("create", "src/main/java/A.java", "class A {}"),
                        new CommitPublisher.FileBlob("update", "src/main/java/B.java", "class B {}")),
                new CommitPublisher.GitAuthor("张三", "zhangsan@bank.com"), "pat");

        assertEquals("newcommit555", result.sha());
        assertEquals(2, result.fileCount());
        assertEquals(List.of(
                "GET /repos/" + repo + "/git/ref/heads/platform-selftest",
                "GET /repos/" + repo + "/git/commits/headsha222",
                "POST /repos/" + repo + "/git/trees",
                "POST /repos/" + repo + "/git/commits",
                "PATCH /repos/" + repo + "/git/refs/heads/platform-selftest"), requests,
                "必须是一批文件一个 commit（trees→commits→refs），不得退化成一次写一个文件的 Contents API");
        assertTrue(requests.stream().noneMatch(r -> r.contains("/contents/")),
                "绝不允许走 Contents API：一文件一 commit 会把审计粒度打碎");
    }

    @Test
    void commitFilesRejectsEmptyFileList() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> client.commitFiles("a/b", "feature", "空提交", List.of(), null, "pat"));
        assertEquals(400, e.getCode());
    }

    @Test
    void commitFilesMapsUpstreamErrorToBusinessException() {
        String repo = "a/b";
        respond("GET", "/repos/" + repo + "/git/ref/heads/feature",
                "{\"object\":{\"sha\":\"headsha222\"}}");
        respond("GET", "/repos/" + repo + "/git/commits/headsha222",
                "{\"tree\":{\"sha\":\"treesha333\"}}");
        respondStatus("POST", "/repos/" + repo + "/git/trees", 500, "{\"message\":\"boom\"}");

        BusinessException e = assertThrows(BusinessException.class,
                () -> client.commitFiles(repo, "feature", "msg",
                        List.of(new CommitPublisher.FileBlob("create", "A.java", "class A {}")), null, "pat"));
        assertEquals(500, e.getCode());
    }

    // ---------- 真实协议：MR / 源码包 / 鉴权头 ----------

    @Test
    void createMergeRequestUsesPullsEndpoint() {
        String repo = "winc218/ai-rd-e2e-trial-20261109";
        respond("POST", "/repos/" + repo + "/pulls",
                "{\"number\":7,\"html_url\":\"https://github.com/" + repo + "/pull/7\",\"state\":\"open\"}");

        GitLabApiClient.MrInfo mr = client.createMergeRequest(repo, "platform-selftest", "main",
                "标题", "描述", "pat");

        assertTrue(mr.exists());
        assertEquals("7", mr.iid());
        assertEquals("open", mr.state());
        assertEquals(List.of("POST /repos/" + repo + "/pulls"), requests);
    }

    @Test
    void getProjectArchiveFollowsZipballEndpoint() {
        String repo = "winc218/ai-rd-e2e-trial-20261109";
        responses.put("GET /repos/" + repo + "/zipball/main", "BINARYZIP");

        byte[] out = client.getProjectArchive(repo, "main", "zip", "pat");

        assertNotNull(out);
        assertTrue(new String(out, StandardCharsets.UTF_8).startsWith("BINARYZIP"));
        assertEquals(List.of("GET /repos/" + repo + "/zipball/main"), requests);
    }

    @Test
    void repoRefMustBeOwnerSlashRepo() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> client.getBranch("not-a-full-name", "main", "pat"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("owner/repo"));
    }

    @Test
    void missingBranchReturnsExistsFalseInsteadOfThrowing() {
        String repo = "a/b";
        respondStatus("GET", "/repos/" + repo + "/git/ref/heads/gone", 404, "{\"message\":\"Not Found\"}");
        GitLabApiClient.BranchInfo info = client.getBranch(repo, "gone", "pat");
        assertFalse(info.exists());
        assertNull(info.commitSha());
    }

    // ---------- 凭据不外泄 ----------

    @Test
    void tokenIsSentToUpstreamButNeverLeaksIntoLogsOrErrors() {
        String repo = "a/b";
        respond("GET", "/repos/" + repo + "/git/ref/heads/main",
                "{\"object\":{\"sha\":\"basesha111\"}}");
        respondStatus("POST", "/repos/" + repo + "/git/refs", 500, "{\"message\":\"boom\"}");

        BusinessException e = assertThrows(BusinessException.class,
                () -> client.createBranch(repo, "feature", "main", "supersecret-pat-value"));
        assertFalse(e.getMessage().contains("supersecret-pat-value"),
                "异常信息会回给前端，绝不能带 token：" + e.getMessage());

        assertEquals("Bearer supersecret-pat-value", lastAuthorization,
                "凭据必须真的发到上游（走 Authorization: Bearer），否则等于没鉴权");

        for (String line : client.callLog()) {
            assertFalse(line.contains("supersecret-pat-value"), "调用日志绝不能带 token：" + line);
        }
    }

    @Test
    void mockArchiveLooksLikeGithubZipballWithPrefix() {
        GitHubApiClient mockClient = new GitHubApiClient(new GitHubConfig());
        byte[] zip = mockClient.getProjectArchive("owner/repo", "main", "zip", null);
        assertTrue(zip.length > 100);
        assertEquals('P', zip[0]);
        assertEquals('K', zip[1]);
    }

}
