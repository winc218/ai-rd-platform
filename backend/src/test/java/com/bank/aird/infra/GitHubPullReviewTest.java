package com.bank.aird.infra;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitHubConfig;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GitHub 的 PR review / 状态 / 描述读写（真实 HTTP，JDK HttpServer）。
 *
 * <h3>为什么这块必须单独钉死</h3>
 * <p>GitLab 的 approve 是<b>可撤销的状态位</b>，GitHub 只有<b>review 事件流</b>。
 * 把两者当同一件事，最典型的事故是「两小时前有人点过 APPROVED，之后又被要求修改」——
 * 用「存在过 APPROVED」判通过，就会在代码已经被要求返工的情况下放行认领。
 * 所以这里的断言重点是<b>旧 approve 不许一直有效</b>。</p>
 *
 * <p>另外三条失败语义也必须钉住，因为它们都<b>不是</b>「未 approve」：</p>
 * <ul>
 *   <li>401/403 → 凭据问题（换个 token 就好）；</li>
 *   <li>404 → PR 号过期（数据不一致）；</li>
 *   <li>5xx → 上游抖动（重试即可）。</li>
 * </ul>
 * <p>三种都不许落成「等人去点通过」——那是三句话里唯一需要用户动手的结论。</p>
 */
class GitHubPullReviewTest {

    private static final String REPO = "winc218/ai-rd-trial";
    private static final String NUMBER = "7";

    private HttpServer server;
    private GitHubApiClient client;
    private final List<String> requests = new ArrayList<>();
    private final List<String> authHeaders = new ArrayList<>();
    private final List<String> bodies = new ArrayList<>();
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
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        requests.add(method + " " + path);
        authHeaders.add(auth);
        bodies.add(body);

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

    private void respond(String method, String path, String body) {
        responses.put(method + " " + path, body);
    }

    private void respondStatus(String method, String path, int status, String body) {
        responses.put(method + " " + path, "STATUS:" + status + ":" + body);
    }

    private String pullsPath() {
        return "/repos/" + REPO + "/pulls/" + NUMBER;
    }

    private String reviewsPath() {
        return pullsPath() + "/reviews";
    }

    /** reviews 回包：GitHub 的形状是数组，按 submitted_at 升序。 */
    private static String reviews(String... loginStatePairs) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < loginStatePairs.length; i += 2) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"id\":").append(i + 1)
                    .append(",\"user\":{\"login\":\"").append(loginStatePairs[i]).append("\"}")
                    .append(",\"state\":\"").append(loginStatePairs[i + 1]).append("\"")
                    .append(",\"submitted_at\":\"2026-11-20T10:0").append(i / 2)
                    .append(":00Z\"}");
        }
        return sb.append(']').toString();
    }

    // ---------- 判据①：最新 review 是 APPROVED → 通过 ----------

    @Test
    @DisplayName("① 最新 review 为 APPROVED → approved=true，且带出 reviewer")
    void latestApprovedMeansApproved() {
        respond("GET", reviewsPath(), reviews("alice", "APPROVED"));

        GitLabApiClient.ApprovalsInfo info = client.getMrApprovals(REPO, NUMBER, "pat");

        assertTrue(info.approved());
        assertEquals("approved", info.state());
        assertEquals(List.of("alice"), info.approvedBy(), "approvedBy 供牵头人归属核对用");
    }

    // ---------- 判据②：APPROVED 之后又 CHANGES_REQUESTED → 不通过 ----------

    @Test
    @DisplayName("② 同一人先 APPROVED 后 CHANGES_REQUESTED → 不通过（旧 approve 不许一直有效）")
    void changesRequestedAfterApproveBlocks() {
        respond("GET", reviewsPath(), reviews("alice", "APPROVED", "alice", "CHANGES_REQUESTED"));

        GitLabApiClient.ApprovalsInfo info = client.getMrApprovals(REPO, NUMBER, "pat");

        assertFalse(info.approved(), "两小时前点过 APPROVED 不代表现在还通过");
        assertEquals("changes_requested", info.state());
        assertTrue(info.approvedBy().isEmpty(), "被要求修改的人不该还挂在 approve 名单里");
    }

    @Test
    @DisplayName("②' APPROVED 之后仅追加 COMMENTED → 仍不通过（取最新一条，不认「曾经点过」）")
    void commentAfterApproveIsNotApproval() {
        respond("GET", reviewsPath(), reviews("alice", "APPROVED", "alice", "COMMENTED"));

        GitLabApiClient.ApprovalsInfo info = client.getMrApprovals(REPO, NUMBER, "pat");

        assertFalse(info.approved(), "最新一条不是 APPROVED 就不是 approve（口径写进了方法注释）");
        assertEquals("review_required", info.state());
    }

    @Test
    @DisplayName("②'' 某人的 CHANGES_REQUESTED 仍是最新 → 别人的后续 approve 盖不过去")
    void standingChangeRequestIsNotOverriddenByAnotherApproval() {
        respond("GET", reviewsPath(), reviews("bob", "CHANGES_REQUESTED", "alice", "APPROVED"));

        GitLabApiClient.ApprovalsInfo info = client.getMrApprovals(REPO, NUMBER, "pat");

        assertFalse(info.approved(), "一个仍然有效的「要求修改」不能被另一个人的通过盖过去");
        assertEquals("changes_requested", info.state());
        assertEquals(List.of("alice"), info.approvedBy(), "谁点了通过仍要如实列出来");
    }

    // ---------- PR 状态：merged 必须翻译出来 ----------

    @Test
    @DisplayName("PR 已合并 → state 翻译成 merged（GitHub 的 state 字段只有 open/closed）")
    void mergedPullIsReportedAsMerged() {
        respond("GET", pullsPath(), "{\"number\":7,\"state\":\"closed\",\"merged\":true,"
                + "\"html_url\":\"https://github.com/winc218/ai-rd-trial/pull/7\"}");

        GitLabApiClient.MrInfo info = client.getMergeRequest(REPO, NUMBER, "pat");

        assertTrue(info.exists());
        assertEquals("merged", info.state(),
                "不翻译的话「未认领却已合并」的绕过检测在 GitHub 上永远看不到合并");
    }

    @Test
    @DisplayName("PR 仍开着 → state=open")
    void openPullStaysOpen() {
        respond("GET", pullsPath(), "{\"number\":7,\"state\":\"open\",\"merged\":false}");

        assertEquals("open", client.getMergeRequest(REPO, NUMBER, "pat").state());
    }

    // ---------- 判据③：失败语义（都不是「未 approve」） ----------

    @Test
    @DisplayName("③ 401/403 → 抛错且消息含「凭据」（不是「未 approve」）")
    void unauthorizedMentionsCredential() {
        respondStatus("GET", reviewsPath(), 401, "{\"message\":\"Bad credentials\"}");

        BusinessException e = assertThrows(BusinessException.class,
                () -> client.getMrApprovals(REPO, NUMBER, "bad-token"));

        assertEquals(403, e.getCode());
        assertTrue(e.getMessage().contains("凭据"), "要说清是凭据问题，换 token 就好：" + e.getMessage());
        assertFalse(e.getMessage().contains("未 approve"));
    }

    @Test
    @DisplayName("③ 404 → 「PR 不存在」（数据过期，不是「未 approve」）")
    void missingPullSaysNotFound() {
        // reviews 端点没登记 → handler 默认 404
        BusinessException e = assertThrows(BusinessException.class,
                () -> client.getMrApprovals(REPO, NUMBER, "pat"));

        assertEquals(404, e.getCode());
        assertTrue(e.getMessage().contains("PR 不存在"), e.getMessage());
    }

    @Test
    @DisplayName("③ 5xx → 原样上抛（不编一个状态出来）")
    void serverErrorPropagates() {
        respondStatus("GET", reviewsPath(), 500, "{\"message\":\"boom\"}");

        assertThrows(UpstreamHttpException.class, () -> client.getMrApprovals(REPO, NUMBER, "pat"),
                "上游抖动必须上抛：编成「未 approve」会让人去等人点通过，而其实只要重试");
    }

    // ---------- 判据⑤：PATCH 只改 body，且用调用方给的写路径 token ----------

    @Test
    @DisplayName("⑤ 更新描述：PATCH 只带 body，且带上传入的写路径 token")
    void patchSendsOnlyBodyAndUsesGivenToken() {
        respond("PATCH", pullsPath(), "{\"number\":7,\"state\":\"open\"}");

        client.updateMergeRequestDescription(REPO, NUMBER, "新描述\n\nReviewed-by: 张开发 <z@abc-bank.com>",
                "write-path-token");

        assertEquals(List.of("PATCH " + pullsPath()), requests);
        assertEquals("Bearer write-path-token", authHeaders.get(0), "写操作必须用写路径凭据");
        String body = bodies.get(0);
        assertTrue(body.contains("\"body\""), body);
        assertFalse(body.contains("\"title\""), "PATCH 是局部更新，不许顺手把 title 一起带上：" + body);
        assertFalse(body.contains("\"state\""), "更不许顺手改 PR 状态：" + body);
    }

    @Test
    @DisplayName("读描述：GET 同一个端点，取 body")
    void readsCurrentDescription() {
        respond("GET", pullsPath(), "{\"number\":7,\"state\":\"open\",\"body\":\"已有的说明\"}");

        assertEquals("已有的说明", client.getMergeRequestDescription(REPO, NUMBER, "pat"));
    }

    @Test
    @DisplayName("元断言：三次调用各自打在自己的端点上")
    void callsHitTheRightEndpoints() {
        respond("GET", reviewsPath(), reviews("alice", "APPROVED"));
        respond("GET", pullsPath(), "{\"number\":7,\"state\":\"open\"}");

        client.getMrApprovals(REPO, NUMBER, "pat");
        client.getMergeRequest(REPO, NUMBER, "pat");

        assertEquals(List.of("GET " + reviewsPath(), "GET " + pullsPath()), requests);
    }
}
