package com.bank.aird.infra;

import com.bank.aird.config.GitLabConfig;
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
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>GitLab 的「变更文件数」必须从 /diff 端点取，且读不出来时不许写成 0</b>。
 *
 * <p><b>缺陷（v1.3 实机）</b>：{@code getCommit} 读的是单 commit 响应里的 {@code diff} 数组，
 * 而 GitLab 的 {@code GET /repository/commits/:sha} <b>根本不返回</b> {@code diff}
 * （逐文件 diff 在 {@code .../commits/:sha/diff}）。于是 {@code changedFileCount} 恒为 0，
 * 回查 {@code passed = … && changedCount > 0} 恒 false，author 一致性校验整段（在
 * {@code if (passed)} 里）根本不执行，{@code identityMatched} 恒 null——模式B 回查永远阻断。
 * 真实仓库上表现为：分支在、commit 在、author 读到了，界面却写「与基线无文件差异」。</p>
 *
 * <p><b>为什么用 JDK {@code HttpServer}</b>：仓库没有 {@code mockwebserver} 的离线依赖，
 * 为一个测试类引新依赖会破坏「无外网也能构建」。这里在 127.0.0.1 上起一个真 HTTP 端点，
 * 顺便把「到底打了哪个 URL」变成可断言的事实（比 mock 客户端更接近真实）。</p>
 */
class GitLabApiClientCommitDiffTest {

    private static final String SHA = "0f5d9e9c703c4b3d8f3b0c1a2d4e5f60718293a4";
    private static final String PROJECT = "order-backend";
    private static final String BASE_PATH = "/api/v4/projects/" + PROJECT + "/repository/commits/" + SHA;

    private HttpServer server;
    private GitLabApiClient client;
    /** 记录每次请求的 path+query，用于断言「打的是 /diff」「翻了第二页」。 */
    private final List<String> requested = new CopyOnWriteArrayList<>();

    /** diff 端点返回的页（key=页码），由各用例决定。 */
    private final List<String> pages = new ArrayList<>();
    private int diffStatus = 200;
    private boolean hasNextPage = false;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();

        GitLabConfig config = new GitLabConfig();
        config.setMock(false);
        config.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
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
        String uri = exchange.getRequestURI().toString();
        requested.add(uri);
        try {
            if (uri.startsWith(BASE_PATH + "/diff")) {
                if (diffStatus != 200) {
                    respond(exchange, diffStatus, "{\"message\":\"500 Internal Server Error\"}");
                    return;
                }
                String query = uri.substring(uri.indexOf('?') + 1);
                String pageParam = query.replaceAll(".*\\bpage=(\\d+).*", "$1");
                int page = Integer.parseInt(pageParam);
                if (hasNextPage && page < pages.size()) {
                    exchange.getResponseHeaders().add("X-Next-Page", String.valueOf(page + 1));
                }
                respond(exchange, 200, pages.get(page - 1));
                return;
            }
            if (uri.startsWith(BASE_PATH)) {
                // 单 commit：**故意带 stats.total 且不带 diff 数组**，与 GitLab 真实响应一致
                respond(exchange, 200, "{\"id\":\"" + SHA + "\","
                        + "\"author_name\":\"winc218\",\"author_email\":\"winc218@users.noreply.github.com\","
                        + "\"committer_name\":\"winc218\",\"committer_email\":\"winc218@users.noreply.github.com\","
                        + "\"message\":\"init\",\"parent_ids\":[],"
                        + "\"stats\":{\"total\":99,\"additions\":99,\"deletions\":0}}");
                return;
            }
            respond(exchange, 404, "{}");
        } catch (RuntimeException e) {
            respond(exchange, 500, "{}");
        }
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    /** 造 n 条 diff 元素（new_path 各不相同）。 */
    private String diffPage(int n, int from) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"old_path\":\"f").append(from + i).append(".java\",")
                    .append("\"new_path\":\"f").append(from + i).append(".java\"}");
        }
        return sb.append(']').toString();
    }

    // ---------- 判据 1：变更文件数来自 /diff，而不是单 commit 的 stats.total ----------

    @Test
    @DisplayName("单 commit 只有 stats.total=99、diff 端点返回 3 个文件 → changedFileCount 必须是 3")
    void changedFileCountComesFromDiffEndpoint() {
        pages.add(diffPage(3, 1));
        hasNextPage = false;

        GitLabApiClient.CommitInfo info = client.getCommit(PROJECT, SHA, "glpat-x");

        assertTrue(info.exists());
        assertEquals(3, info.changedFileCount().intValue(),
                "必须按 /diff 的真实条数算；读 stats.total 或单 commit 的 diff 字段都会错");
        assertEquals(List.of("f1.java", "f2.java", "f3.java"), info.changedFiles());
        assertTrue(info.changedFileCountKnown());
        assertTrue(requested.stream().anyMatch(u -> u.startsWith(BASE_PATH + "/diff")),
                "必须请求 /diff 端点，实际请求：" + requested);
        assertTrue(requested.stream().anyMatch(u -> u.startsWith(BASE_PATH + "?")
                        || u.endsWith(BASE_PATH)),
                "单 commit 详情仍要照常取（author/committer/parents 在那里）：" + requested);
        assertEquals("winc218", info.authorName());
    }

    // ---------- 判据 2：分页跟随 X-Next-Page ----------

    @Test
    @DisplayName("第一页满 100 条且带 X-Next-Page: 2 → 必须请求第二页并合并（100+2=102）")
    void paginationFollowsNextPageHeader() {
        pages.add(diffPage(100, 1));
        pages.add(diffPage(2, 101));
        hasNextPage = true;

        GitLabApiClient.CommitInfo info = client.getCommit(PROJECT, SHA, "glpat-x");

        assertEquals(102, info.changedFileCount().intValue(), "两页必须合并，否则大 commit 被少算成 100");
        assertEquals(102, info.changedFiles().size());
        assertTrue(requested.stream().anyMatch(u -> u.contains("/diff") && u.contains("page=1")),
                "缺第一页请求：" + requested);
        assertTrue(requested.stream().anyMatch(u -> u.contains("/diff") && u.contains("page=2")),
                "缺第二页请求（X-Next-Page 被忽略了）：" + requested);
        assertTrue(requested.stream().anyMatch(u -> u.contains("per_page=100")),
                "必须显式要 per_page=100，否则默认 20 会让页数翻倍：" + requested);
    }

    // ---------- 判据 3：diff 读失败 → 未知（不是 0） ----------

    @Test
    @DisplayName("diff 端点 500：changedFileCount 是「未知」而不是 0，且原因被带出来")
    void diffFailureYieldsUnknownNotNull() {
        pages.add(diffPage(3, 1));
        diffStatus = 500;

        GitLabApiClient.CommitInfo info = client.getCommit(PROJECT, SHA, "glpat-x");

        assertTrue(info.exists(), "commit 本身读到了，只是 diff 没读到");
        assertFalse(info.changedFileCountKnown(), "读不出来必须是「未知」");
        assertNull(info.changedFileCount(), "不许用 0 冒充——0 的含义是「查过了，确实没有差异」");
        assertTrue(info.diffError() != null && !info.diffError().isBlank(),
                "原因要带出来，否则回查只说「读不到」等于没说");
    }

    // ---------- 判据 4：真的 0 个文件 ----------

    @Test
    @DisplayName("diff 端点明确返回空数组：这才是真的 0（与「读不出来」区分开）")
    void emptyDiffIsTrulyZero() {
        pages.add("[]");
        hasNextPage = false;

        GitLabApiClient.CommitInfo info = client.getCommit(PROJECT, SHA, "glpat-x");

        assertTrue(info.changedFileCountKnown());
        assertEquals(0, info.changedFileCount().intValue(), "空数组 = 确实没有变更");
        assertNull(info.diffError(), "成功读到空数组时不该带错误原因");
    }
}
