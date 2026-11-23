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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>compare 端点必须按真实响应形状解析</b>（{@code {"diffs":[…]}}，不是裸数组），且失败不许变 0。
 *
 * <p><b>为什么这类断言必须走真 HTTP</b>：上一轮 {@code getCommit} 就是读错了字段
 * （单 commit 响应里没有 {@code diff}），结果「变更文件数」恒为 0、回查永远不通过，
 * 而所有 mock 用例全绿——因为 mock 里怎么塞、代码就怎么读，两边一起错看不出来。
 * compare 同理：它返回的是<b>对象</b>（{@code diffs} 在里面），若按数组读会得到 0 → 所有分支
 * 都变成「与基线没有差异」，界面一切正常、只是没人能交付。这条只能靠真实报文体钉住。</p>
 */
class GitLabApiClientCompareTest {

    private static final String PROJECT = "order-backend";
    private static final String BASE = "aaaa1111bbbb2222cccc3333dddd4444eeee5555";
    private static final String HEAD = "0f5d9e9c703c4b3d8f3b0c1a2d4e5f60718293a4";
    private static final String BASE_PATH = "/api/v4/projects/" + PROJECT + "/repository/compare";

    private HttpServer server;
    private GitLabApiClient client;
    private final List<String> requested = new CopyOnWriteArrayList<>();

    /** 每页的 diffs 数组体（不含外层对象，由 {@link #respond} 包起来）。 */
    private final List<String> diffPages = new ArrayList<>();
    private int status = 200;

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
        if (!uri.startsWith(BASE_PATH)) {
            respond(exchange, 404, "{}");
            return;
        }
        if (status != 200) {
            respond(exchange, status, "{\"message\":\"500 Internal Server Error\"}");
            return;
        }
        String query = uri.contains("?") ? uri.substring(uri.indexOf('?') + 1) : "";
        String pageParam = query.replaceAll(".*\\bpage=(\\d+).*", "$1");
        int page = pageParam.matches("\\d+") ? Integer.parseInt(pageParam) : 1;
        if (page < diffPages.size()) {
            exchange.getResponseHeaders().add("X-Next-Page", String.valueOf(page + 1));
        }
        // 真实形状：**对象**，diffs 在字段里（不是裸数组）
        respond(exchange, 200, "{\"commit\":{\"id\":\"" + HEAD + "\"},\"diffs\":" + diffPages.get(page - 1) + "}");
    }

    private void respond(HttpExchange exchange, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    /** 造 n 条 diff（new_path 各不相同；第一条故意 new_path 为空，用来验证 rename 回退 old_path）。 */
    private String diffArray(int n, int from, boolean firstIsRename) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(',');
            }
            String newPath = (firstIsRename && i == 0) ? "" : "dir/f" + (from + i) + ".java";
            sb.append("{\"old_path\":\"dir/old").append(from + i).append(".java\",")
                    .append("\"new_path\":\"").append(newPath).append("\"}");
        }
        return sb.append(']').toString();
    }

    // ---------- 1. 解析对象里的 diffs，rename 回退 old_path ----------

    @Test
    @DisplayName("compare 返回对象（diffs 字段）：3 个文件、rename 时回退 old_path，且打对了 URL")
    void parsesDiffsFromObjectResponse() {
        diffPages.add(diffArray(3, 1, true));

        GitLabApiClient.CompareInfo info = client.compare(PROJECT, BASE, HEAD, "glpat-x");

        assertTrue(info.known(), "正常响应应为已知：" + info.error());
        assertEquals(3, info.count(), "必须读 diffs 字段里的条数（按裸数组读会得 0）");
        assertEquals(List.of("dir/old1.java", "dir/f2.java", "dir/f3.java"), info.changedFiles(),
                "new_path 为空时（rename）要回退 old_path");
        assertTrue(requested.stream().anyMatch(u -> u.startsWith(BASE_PATH + "?")),
                "必须打 compare 端点，实际：" + requested);
        assertTrue(requested.stream().anyMatch(u -> u.contains("from=" + BASE)),
                "要带 from=基线 sha：" + requested);
        assertTrue(requested.stream().anyMatch(u -> u.contains("to=" + HEAD)), "要带 to=head：" + requested);
        assertTrue(requested.stream().anyMatch(u -> u.contains("straight=true")),
                "要 straight=true（否则 GitLab 会按 merge-base 猜，基线就不固定了）：" + requested);
        assertTrue(requested.stream().anyMatch(u -> u.contains("per_page=100")),
                "要显式 per_page=100，否则默认 20 页数翻倍：" + requested);
    }

    // ---------- 2. 分页：跟随 X-Next-Page ----------

    @Test
    @DisplayName("diffs 分页：第一页满 100 + X-Next-Page:2 → 请求第二页并合并（102）")
    void paginatesDiffs() {
        diffPages.add(diffArray(100, 1, false));
        diffPages.add(diffArray(2, 101, false));

        GitLabApiClient.CompareInfo info = client.compare(PROJECT, BASE, HEAD, "glpat-x");

        assertEquals(102, info.count(), "两页必须合并，否则大分支的差异被少算成 100");
        assertTrue(requested.stream().anyMatch(u -> u.contains("page=1")), "缺第一页：" + requested);
        assertTrue(requested.stream().anyMatch(u -> u.contains("page=2")),
                "缺第二页（X-Next-Page 被忽略）：" + requested);
    }

    // ---------- 3. 失败 → 未知（不是 0） ----------

    @Test
    @DisplayName("compare 500：known=false 且带原因——绝不返回「0 个差异」")
    void failureIsUnknownNotZero() {
        diffPages.add(diffArray(1, 1, false));
        status = 500;

        GitLabApiClient.CompareInfo info = client.compare(PROJECT, BASE, HEAD, "glpat-x");

        assertFalse(info.known(), "读失败必须是未知");
        assertTrue(info.error() != null && !info.error().isBlank(), "要带出原因，便于判断是权限还是故障");
        assertTrue(info.count() == 0, "字段上仍是 0，但调用方必须先看 known()——本断言锁住这个契约");
    }

    /** 元断言：`{}` 这种没有 diffs 的响应要落成「0 个差异且已知」，不能变成未知（否则会误伤空比较）。 */
    @Test
    @DisplayName("元断言：diffs 为空数组 → known 且 count=0（这是「确实没差异」这个事实结论）")
    void emptyDiffsIsAKnownZero() {
        diffPages.add("[]");

        GitLabApiClient.CompareInfo info = client.compare(PROJECT, BASE, HEAD, "glpat-x");

        assertTrue(info.known(), "空数组是事实结论，不是未知：" + info.error());
        assertEquals(0, info.count());
    }
}
