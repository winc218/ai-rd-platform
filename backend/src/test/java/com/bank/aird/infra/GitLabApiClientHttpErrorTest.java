package com.bank.aird.infra;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitLabConfig;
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
 * GitLab 客户端在<b>真实 HTTP</b> 下的失败语义：非 2xx 必须抛错，不能返回「成功 null」。
 *
 * <p><b>要钉死的故障（v1.2 实机）</b>：{@code call()} 对非 2xx 只 {@code log.warn} 后
 * {@code return null}；{@code commitFiles} 于是返回 {@code sha = null} 的「成功」结果，
 * 调用方 {@code PlatformGenCoordinator} 照样把任务置为「已推送分支」。
 * 用户看到绿色成功、仓库里什么都没有——上游拒绝提交这一事实被完全吞掉。</p>
 *
 * <p><b>为什么用 JDK 自带 {@code HttpServer}</b>：本项目硬约束「无外网也要能构建」，
 * 不为一个测试类引入 MockWebServer；既有 {@code GitHubApiClientTest} 与
 * {@code OpenAiCompatAiClientTest} 都是这个做法，此处沿用。</p>
 *
 * <p><b>为什么同时测读路径</b>：不能一刀切。查分支/查 commit/查 MR 依赖「查无此项」这个结果，
 * 把 404 也变成异常，会把正常的「分支还不存在」变成 500 报错。</p>
 */
class GitLabApiClientHttpErrorTest {

    private HttpServer server;
    private GitLabApiClient client;
    /** 收到的请求（method + path），用于证明「确实打到了这个端点」。 */
    private final List<String> requests = new ArrayList<>();
    /** 预置响应：key = "METHOD path"，value = "STATUS:<code>:<body>" 或纯 body（默认 200）。 */
    private final Map<String, String> responses = new ConcurrentHashMap<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();

        GitLabConfig config = new GitLabConfig();
        config.setMock(false);
        config.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
        config.setToken("token-from-config");
        config.setTimeoutSeconds(5);
        client = new GitLabApiClient(config);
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
            canned = "{\"message\":\"404 Not Found\"}";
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

    private static final String PROJ = "proj";
    private static final String COMMITS_PATH = "/api/v4/projects/" + PROJ + "/repository/commits";
    private static final String MR_PATH = "/api/v4/projects/" + PROJ + "/merge_requests";
    private static final String BRANCHES_PATH = "/api/v4/projects/" + PROJ + "/repository/branches";

    private CommitPublisher.CommitResult commit(List<CommitPublisher.FileBlob> files) {
        return client.commitFiles(PROJ, "feature/REQ-1", "feat: 生成", files,
                new CommitPublisher.GitAuthor("张开发", "zhang@bank.com"), "glpat-x");
    }

    private List<CommitPublisher.FileBlob> oneFile() {
        return List.of(new CommitPublisher.FileBlob("create", "src/A.java", "class A {}"));
    }

    // ---------- 写路径：非 2xx 必须抛错 ----------

    @Test
    void commitFilesRejectedByUpstreamThrowsInsteadOfReturningNullSha() {
        respondStatus("POST", COMMITS_PATH, 400,
                "{\"message\":\"A file with this name already exists\"}");

        BusinessException ex = assertThrows(BusinessException.class, () -> commit(oneFile()),
                "上游拒绝提交时必须抛错，不得返回 sha=null 的「成功」结果");

        assertTrue(ex.getMessage().contains("400"), "文案必须带上游状态码：" + ex.getMessage());
        assertTrue(ex.getMessage().contains("already exists"),
                "文案必须带上游响应体，否则排查时看不到真实原因：" + ex.getMessage());
        assertEquals(400, ex.getCode(), "上游 4xx 对应用户可自行纠正的业务错误");
    }

    @Test
    void commitFilesUpstreamServerErrorThrowsAsServiceUnavailable() {
        respondStatus("POST", COMMITS_PATH, 500, "{\"message\":\"internal\"}");

        BusinessException ex = assertThrows(BusinessException.class, () -> commit(oneFile()));
        assertEquals(503, ex.getCode(),
                "上游 5xx 是「服务不可用」而不是「请求参数不合法」，不能让用户去改参数");
    }

    @Test
    void commitFilesUpstreamOkWithoutShaNowThrows() {
        // 【契约已收紧】上游 200 但响应体不含 id：这一层<b>必须抛</b>。
        //
        // 旧契约是「返回 sha=null 的成功，由调用方守卫」。实践下来那是把风险
        // 推给每一个调用方，而任何新调用方都会踩：拿到 CommitResult 就当提交成功，
        // 于是「上游拒绝」在页面显示成「已推送」。现在提交动作没拿到 id 即视为未确认。
        respond("POST", COMMITS_PATH, "{}");

        BusinessException ex = assertThrows(BusinessException.class, () -> commit(oneFile()),
                "没有 commit id 就不是一次成功的提交");
        assertEquals(502, ex.getCode());
        assertTrue(ex.getMessage().contains("未返回 commit id"), ex.getMessage());
    }

    @Test
    void createMergeRequestRejectedByUpstreamThrows() {
        respondStatus("POST", MR_PATH, 400, "{\"message\":\"branch does not exist\"}");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> client.createMergeRequest(PROJ, "feature/REQ-1", "main", "标题", "描述", "glpat-x"));
        assertTrue(ex.getMessage().contains("branch does not exist"), ex.getMessage());
    }

    @Test
    void updateMergeRequestDescriptionRejectedByUpstreamThrows() {
        respondStatus("PUT", MR_PATH + "/7", 404, "{\"message\":\"404 Not Found\"}");

        assertThrows(BusinessException.class,
                () -> client.updateMergeRequestDescription(PROJ, "7", "新描述", "glpat-x"));
    }

    // ---------- 读路径：「查无此项」不能被变成异常 ----------

    @Test
    void getBranch404StillReportsNotExists() {
        respondStatus("GET", BRANCHES_PATH + "/nope", 404, "{\"message\":\"404 Branch Not Found\"}");

        GitLabApiClient.BranchInfo info = client.getBranch(PROJ, "nope", "glpat-x");
        assertFalse(info.exists(), "分支不存在是正常业务结果，不能抛错");
        assertNull(info.commitSha());
    }

    @Test
    void getCommit404StillReportsNotExists() {
        respondStatus("GET", "/api/v4/projects/" + PROJ + "/repository/commits/deadbeef", 404,
                "{\"message\":\"404 Commit Not Found\"}");

        GitLabApiClient.CommitInfo info = client.getCommit(PROJ, "deadbeef", "glpat-x");
        assertFalse(info.exists(), "commit 不存在是正常业务结果（认领回查会用到）");
    }

    @Test
    void getMergeRequest404StillReportsUnknown() {
        respondStatus("GET", MR_PATH + "/9", 404, "{\"message\":\"404 Not Found\"}");

        GitLabApiClient.MrInfo info = client.getMergeRequest(PROJ, "9", "glpat-x");
        assertFalse(info.exists());
        assertEquals("unknown", info.state(), "「查不到」与「已关闭」是两件事，不能用同一个状态表示");
    }

    @Test
    void whoAmIUnauthorizedReportsInvalidCredentialInsteadOfThrowing() {
        // 凭据校验的业务语义是「有效/无效」两个结果，不是异常。
        respondStatus("GET", "/api/v4/user", 401, "{\"message\":\"401 Unauthorized\"}");

        GitLabApiClient.UserInfo info = client.whoAmI("bad-token");
        assertFalse(info.valid(), "token 无效应返回「无效」，而不是把校验流程变成 500");
    }

    // ---------- 建分支：已存在要能回查，真失败要抛 ----------

    @Test
    void createBranchOnExistingBranchFallsBackToLookup() {
        // 首次建分支被上游拒绝（已存在），回查能查到 → 幂等成功
        respondStatus("POST", BRANCHES_PATH, 400, "{\"message\":\"Branch already exists\"}");
        respond("GET", BRANCHES_PATH + "/feature/REQ-1",
                "{\"name\":\"feature/REQ-1\",\"commit\":{\"id\":\"sha-existing\"}}");

        GitLabApiClient.BranchInfo info = client.createBranch(PROJ, "feature/REQ-1", "main", "glpat-x");
        assertTrue(info.exists(), "分支已存在属于幂等成功，不能当成失败");
        assertEquals("sha-existing", info.commitSha());
        assertTrue(requests.contains("GET " + BRANCHES_PATH + "/feature/REQ-1"),
                "回查请求必须真的发出去：" + requests);
    }

    @Test
    void createBranchRealFailureStillThrowsAfterLookupMiss() {
        // 鉴权失败：回查也查不到 → 必须把原始失败抛出来，不能当成「建好了」
        respondStatus("POST", BRANCHES_PATH, 401, "{\"message\":\"401 Unauthorized\"}");
        respondStatus("GET", BRANCHES_PATH + "/feature/REQ-1", 401, "{\"message\":\"401 Unauthorized\"}");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> client.createBranch(PROJ, "feature/REQ-1", "main", "glpat-x"));
        assertTrue(ex.getMessage().contains("401"), "要报鉴权失败本身：" + ex.getMessage());
    }

    // ---------- 成功路径不能被改坏 ----------

    @Test
    void successfulCommitStillReturnsSha() {
        respond("POST", COMMITS_PATH, "{\"id\":\"abc123def456\",\"short_id\":\"abc123d\"}");

        CommitPublisher.CommitResult result = commit(oneFile());
        assertEquals("abc123def456", result.sha());
        assertEquals(1, result.fileCount());
        assertNotNull(result.commitUrl());
    }

    @Test
    void emptySuccessBodyForCommitThrowsBecauseNoCommitId() {
        // 空体在读取类端点是正常的（204 语义），但<b>提交</b>拿到空体意味着
        // 我们无法证明这次提交真的发生了——没有 id 就没有可核对的对象。
        // 这与「读不到某项」不同：读不到可以返回空，提交没有回执不能当成功。
        respond("POST", COMMITS_PATH, "");

        BusinessException ex = assertThrows(BusinessException.class, () -> commit(oneFile()),
                "提交没有回执不能视为成功");
        assertEquals(502, ex.getCode());
    }
}
