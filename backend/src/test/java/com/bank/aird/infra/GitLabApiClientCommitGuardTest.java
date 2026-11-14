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
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code commitFiles} 在<b>没拿到 commit id</b> 时必须抛错，不能返回 sha=null 的「成功」。
 *
 * <p><b>为什么要在这一层收</b>：调用方 {@code PlatformGenCoordinator} 在 PR #5 已补了第二层防线
 * （{@code commit.sha()} 为空 → 留痕 + 502），但那是<b>调用方</b>的防线。
 * {@code commitFiles} 自己仍会返回 {@code CommitResult(sha=null, ...)}——
 * 任何其它调用方（含将来新增的、或从别处复用的）拿到这个返回值都会当成提交成功，
 * 于是「上游拒绝提交」在页面上显示成「已推送」。</p>
 *
 * <p><b>与 {@code call()} 的关系</b>：本类只收紧 {@code commitFiles} 的返回值语义，
 * <b>不动 {@code call()} 的公共宽松行为</b>——{@code getMergeRequest} / {@code updateMergeRequestDescription}
 * 等读路径依赖「非 2xx 返回 null」表达「查无此项」。所以这里的判据是
 * 「<b>提交动作走完了但没有 commit id</b>」→ 抛错，而不是「所有非 2xx 都抛」。</p>
 */
class GitLabApiClientCommitGuardTest {

    private static final String PROJECT = "group/demo";

    private HttpServer server;
    private GitLabApiClient client;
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
        // 请求体必须读掉，否则某些平台下连接会卡住
        exchange.getRequestBody().readAllBytes();
        String path = exchange.getRequestURI().getPath();
        String canned = responses.getOrDefault(method + " " + path, responses.get(method));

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

    private void respond(String method, String body) {
        responses.put(method, body);
    }

    private CommitPublisher.CommitResult commit() {
        return client.commitFiles(PROJECT, "feature/REQ-1", "feat: 生成",
                List.of(new CommitPublisher.FileBlob("create", "src/main/java/A.java", "class A {}"),
                        new CommitPublisher.FileBlob("create", "src/main/java/B.java", "class B {}")),
                new CommitPublisher.GitAuthor("张开发", "zhang@bank.com"), "pat");
    }

    // ---------- 三步判据 ----------

    @Test
    void commitFiles_抛出异常_when_上游返回2xx但无id() {
        // 2xx、能解析成 JSON，但没有 id 字段：调用方拿到的 sha 会是 null
        respond("POST", "{\"title\":\"A file with this name already exists\",\"message\":\"whatever\"}");

        BusinessException e = assertThrows(BusinessException.class, this::commit,
                "没有 commit id 就不是一次成功的提交，必须抛错而不是返回 sha=null 的 CommitResult");

        assertEquals(502, e.getCode(), "上游没给出 commit id 属于「提交未获确认」，落 502 让前端走网关错误态");
        assertTrue(e.getMessage().contains("未返回 commit id"),
                "文案要说清「没拿到 commit id」，实际：" + e.getMessage());
        assertTrue(e.getMessage().contains("不能视为成功"),
                "文案必须点明「不能视为成功」，否则调用方仍可能把它当成功处理");
    }

    @Test
    void commitFiles_抛出异常_when_上游非2xx() {
        respond("POST", "STATUS:400:{\"message\":\"A file with this name already exists\"}");

        BusinessException e = assertThrows(BusinessException.class, this::commit,
                "上游拒绝提交必须抛错，不能被吞成「成功」");
        assertTrue(e.getCode() == 400 || e.getCode() == 502,
                "上游 400 应当原样上抛（400）或按未确认处理（502），实际：" + e.getCode());
    }

    @Test
    void commitFiles_正常返回时_sha非空() {
        respond("POST", "{\"id\":\"abc123def\",\"short_id\":\"abc123\",\"title\":\"feat: 生成\"}");

        CommitPublisher.CommitResult result = commit();

        assertNotNull(result, "正常路径必须返回结果");
        assertEquals("abc123def", result.sha(), "sha 取上游返回的 id");
        assertEquals(2, result.fileCount(), "fileCount 等于入参文件数");
    }

    // ---------- 边界：空白 id 与 null 同样不能当成功 ----------

    @Test
    void commitFiles_抛出异常_when_id是空字符串() {
        respond("POST", "{\"id\":\"\"}");

        BusinessException e = assertThrows(BusinessException.class, this::commit,
                "id 是空串同样等于没有 commit id");
        assertEquals(502, e.getCode());
    }

    @Test
    void commitFiles_抛出异常_when_id是有空白的字符串() {
        respond("POST", "{\"id\":\"   \"}");

        assertThrows(BusinessException.class, this::commit, "只有空白的 id 同样是无效 id");
    }
}
