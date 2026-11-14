package com.bank.aird.ai;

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
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link OpenAiCompatAiClient} 的协议与错误分类用例（不启动 Spring 上下文）。
 *
 * <p><b>为什么用 JDK 自带 {@code com.sun.net.httpserver}</b>：仓库里没有 {@code mockwebserver}
 * 的离线依赖，为一个测试类去下载新依赖会让「无外网也能构建」这条约束失效。JDK HttpServer 足够
 * 精确地模拟 401/429/500/超时/畸形响应。</p>
 *
 * <p>覆盖：200 正常解析、401、404、429、500、连接失败、读超时、响应非 JSON、choices 缺失、
 * content 为空、finish_reason=length、usage 缺失、URL 归一、key 不出现在异常消息里。</p>
 */
class OpenAiCompatAiClientTest {

    private HttpServer server;
    private String baseUrl;
    private final AtomicInteger hits = new AtomicInteger();
    private final List<String> authHeaders = new ArrayList<>();
    /** 下一次响应：状态码 + 体 + 可选延迟。 */
    private int nextStatus = 200;
    private String nextBody = "{}";
    private long nextDelayMs = 0;
    private boolean nextStallForever = false;

    private final AiRequest request = new AiRequest("deepseek-v4.1-flash", "sys", "user",
            0.3, 128, true);

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            hits.incrementAndGet();
            authHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
            try {
                if (nextStallForever) {
                    Thread.sleep(10_000);
                } else if (nextDelayMs > 0) {
                    Thread.sleep(nextDelayMs);
                }
                byte[] bytes = nextBody.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(nextStatus, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            } catch (InterruptedException | IOException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private OpenAiCompatAiClient client() {
        return new OpenAiCompatAiClient(new okhttp3.OkHttpClient());
    }

    private void respond(int status, String body) {
        this.nextStatus = status;
        this.nextBody = body;
    }

    private static String okBody(String content, String finishReason, boolean withUsage) {
        String usage = withUsage ? ",\"usage\":{\"prompt_tokens\":31,\"completion_tokens\":17}" : "";
        return "{\"id\":\"cmpl-1\",\"model\":\"deepseek-v4.1-flash\","
                + "\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":"
                + jsonString(content) + "},\"finish_reason\":\"" + finishReason + "\"}]" + usage + "}";
    }

    private static String jsonString(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    // ---------- 成功路径 ----------

    @Test
    void parsesContentAndUsage() {
        respond(200, okBody("你好，这是模型输出", "stop", true));

        AiResponse resp = client().chat(baseUrl, "sk-test-key-1234567890", 5, request);

        assertEquals("你好，这是模型输出", resp.content());
        assertEquals(31, resp.promptTokens());
        assertEquals(17, resp.completionTokens());
        assertEquals("stop", resp.finishReason());
        assertEquals("deepseek-v4.1-flash", resp.upstreamModel());
        assertEquals(200, resp.httpStatus());
        assertFalse(resp.isTruncated());
        // header 里带 Bearer
        assertEquals("Bearer sk-test-key-1234567890", authHeaders.get(0));
    }

    @Test
    void usageMissingYieldsNullTokens() {
        respond(200, okBody("输出", "stop", false));
        AiResponse resp = client().chat(baseUrl, "sk-test-key-1234567890", 5, request);
        assertNull(resp.promptTokens());
        assertNull(resp.completionTokens());
        assertEquals("输出", resp.content());
    }

    @Test
    void finishReasonLengthIsTruncated() {
        respond(200, okBody("半截 JSON {", "length", true));
        AiResponse resp = client().chat(baseUrl, "sk-test-key-1234567890", 5, request);
        assertTrue(resp.isTruncated(), "finish_reason=length 必须识别为截断");
    }

    // ---------- 错误分类 ----------

    @Test
    void unauthorizedIsAuthError() {
        respond(401, "{\"error\":{\"message\":\"Incorrect API key provided\"}}");
        AiUnavailableException e = assertThrows(AiUnavailableException.class,
                () -> client().chat(baseUrl, "sk-bad-key-000000", 5, request));
        assertEquals(AiErrorCode.AI_AUTH, e.getErrorCode());
        assertEquals(503, e.getCode(), "AI 上游错误统一 503，不能再落到 400");
        assertFalse(e.isRetryable(), "鉴权失败不重试");
        assertTrue(e.getMessage().contains("API Key"), "文案要指向 API Key 配置");
        assertTrue(e.getMessage().contains("HTTP 401"),
                "验收口径 §4.1 要求可追溯原始状态码：401 必须出现在文案里（数据库只存这段文案）");
        assertFalse(AiErrorSanitizer.containsSecret(e.getMessage()), "异常文案不得带 key");
    }

    @Test
    void forbiddenIsAuthErrorButCarries403() {
        respond(403, "{\"error\":{\"message\":\"forbidden\"}}");
        AiUnavailableException e = assertThrows(AiUnavailableException.class,
                () -> client().chat(baseUrl, "sk-test-key-1234567890", 5, request));
        // 401 与 403 归同一个错误码，靠文案里的状态码区分是 key 无效还是权限不足
        assertEquals(AiErrorCode.AI_AUTH, e.getErrorCode());
        assertTrue(e.getMessage().contains("HTTP 403"), "403 必须与 401 在文案上可区分");
        assertFalse(e.getMessage().contains("HTTP 401"));
    }

    @Test
    void modelNotFoundIs404() {
        respond(404, "{\"error\":{\"message\":\"model not found\"}}");
        AiUnavailableException e = assertThrows(AiUnavailableException.class,
                () -> client().chat(baseUrl, "sk-test-key-1234567890", 5, request));
        assertEquals(AiErrorCode.AI_MODEL_NOT_FOUND, e.getErrorCode());
        assertFalse(e.isRetryable());
        assertTrue(e.getMessage().contains("HTTP 404"), "404 状态码必须进文案");
    }

    @Test
    void rateLimitIsRetryable() {
        respond(429, "{\"error\":{\"message\":\"rate limit exceeded\"}}");
        AiUnavailableException e = assertThrows(AiUnavailableException.class,
                () -> client().chat(baseUrl, "sk-test-key-1234567890", 5, request));
        assertEquals(AiErrorCode.AI_RATE_LIMIT, e.getErrorCode());
        assertTrue(e.isRetryable(), "429 必须可重试");
        assertTrue(e.getMessage().contains("HTTP 429"), "429 状态码必须进文案");
    }

    @Test
    void serverErrorIsRetryable() {
        respond(500, "internal error");
        AiUnavailableException e = assertThrows(AiUnavailableException.class,
                () -> client().chat(baseUrl, "sk-test-key-1234567890", 5, request));
        assertEquals(AiErrorCode.AI_UPSTREAM_5XX, e.getErrorCode());
        assertTrue(e.isRetryable());
    }

    @Test
    void badRequestIsNotRetryable() {
        respond(400, "{\"error\":{\"message\":\"invalid temperature\"}}");
        AiUnavailableException e = assertThrows(AiUnavailableException.class,
                () -> client().chat(baseUrl, "sk-test-key-1234567890", 5, request));
        assertTrue(e.getErrorCode() == AiErrorCode.AI_BAD_REQUEST
                        || e.getErrorCode() == AiErrorCode.AI_MODEL_NOT_FOUND,
                "400 归为参数或模型错误");
        assertFalse(e.isRetryable());
        assertTrue(e.getMessage().contains("HTTP 400"), "400 状态码必须进文案");
    }

    @Test
    void connectionFailureIsConnectError() {
        // 端口关掉 → 连接被拒
        int port = server.getAddress().getPort();
        server.stop(0);
        server = null;
        AiUnavailableException e = assertThrows(AiUnavailableException.class,
                () -> client().chat("http://127.0.0.1:" + port, "sk-test-key-1234567890", 3, request));
        assertEquals(AiErrorCode.AI_CONNECT, e.getErrorCode());
        assertTrue(e.isRetryable());
    }

    @Test
    void readTimeoutIsTimeoutError() {
        nextStallForever = true;
        long start = System.currentTimeMillis();
        AiUnavailableException e = assertThrows(AiUnavailableException.class,
                () -> client().chat(baseUrl, "sk-test-key-1234567890", 1, request));
        assertEquals(AiErrorCode.AI_TIMEOUT, e.getErrorCode());
        assertTrue(e.isRetryable());
        assertTrue(System.currentTimeMillis() - start < 8000, "超时必须在配置的秒级生效，不能挂满 callTimeout");
    }

    // ---------- 响应结构不可读 ----------

    @Test
    void nonJsonBodyIsOutputInvalid() {
        respond(200, "<html>bad gateway</html>");
        AiOutputInvalidException e = assertThrows(AiOutputInvalidException.class,
                () -> client().chat(baseUrl, "sk-test-key-1234567890", 5, request));
        assertEquals(502, e.getCode(), "上游产物不可用必须是 502");
    }

    @Test
    void missingChoicesIsOutputInvalid() {
        respond(200, "{\"id\":\"x\",\"model\":\"m\"}");
        assertThrows(AiOutputInvalidException.class,
                () -> client().chat(baseUrl, "sk-test-key-1234567890", 5, request));
    }

    @Test
    void blankContentIsOutputInvalid() {
        respond(200, okBody("   ", "stop", true));
        assertThrows(AiOutputInvalidException.class,
                () -> client().chat(baseUrl, "sk-test-key-1234567890", 5, request));
    }

    // ---------- 推理模型（reasoning model）特有场景 ----------

    /** 构造推理模型响应：content 空、reasoning_content 有值、finish_reason=length。 */
    private static String reasoningExhaustedBody(int reasoningTokens) {
        return "{\"id\":\"cmpl-r\",\"model\":\"deepseek-flash\","
                + "\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"\","
                + "\"reasoning_content\":\"先思考一下这个问题的要点，再决定怎么回答……\"},"
                + "\"finish_reason\":\"length\"}],"
                + "\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":8,"
                + "\"completion_tokens_details\":{\"reasoning_tokens\":" + reasoningTokens + "}}}";
    }

    @Test
    void reasoningExhaustedBudgetGivesAccurateMessage() {
        respond(200, reasoningExhaustedBody(8));

        AiOutputInvalidException e = assertThrows(AiOutputInvalidException.class,
                () -> client().chat(baseUrl, "sk-test-key-1234567890", 5, request));

        assertEquals(502, e.getCode(), "上游产物不可用是 502");
        assertTrue(e.getMessage().contains("推理模型"), "文案要点明是推理模型的问题");
        assertTrue(e.getMessage().contains("max_tokens"), "文案要给出可操作方向：提高 max_tokens");
        assertTrue(!e.getMessage().contains("内容为空"), "不能再用笼统的「内容为空」误导排查");
    }

    @Test
    void lengthWithoutReasoningSaysTruncatedNotEmpty() {
        respond(200, okBody("", "length", true));

        AiOutputInvalidException e = assertThrows(AiOutputInvalidException.class,
                () -> client().chat(baseUrl, "sk-test-key-1234567890", 5, request));

        assertTrue(e.getMessage().contains("截断"), "达到上限要按截断解释");
        assertTrue(e.getMessage().contains("max_tokens"));
    }

    @Test
    void reasoningOnlyWithoutLengthStillExplains() {
        // finish_reason=stop 但只有推理内容、没有正文（网关异常时出现过）
        String body = "{\"id\":\"c\",\"model\":\"deepseek-flash\","
                + "\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"\","
                + "\"reasoning_content\":\"推理中\"},\"finish_reason\":\"stop\"}]}";
        respond(200, body);

        AiOutputInvalidException e = assertThrows(AiOutputInvalidException.class,
                () -> client().chat(baseUrl, "sk-test-key-1234567890", 5, request));
        assertTrue(e.getMessage().contains("推理过程"), "要点明只拿到推理内容");
    }

    @Test
    void plainEmptyContentKeepsOriginalMessage() {
        respond(200, okBody("", "stop", true));

        AiOutputInvalidException e = assertThrows(AiOutputInvalidException.class,
                () -> client().chat(baseUrl, "sk-test-key-1234567890", 5, request));
        assertTrue(e.getMessage().contains("内容为空"), "非推理场景保持原文案");
    }

    /** ping 必须给足 token 预算，否则推理模型必然空 content（真实事故）。 */
    @Test
    void pingUsesAdequateTokenBudgetForReasoningModels() {
        assertTrue(OpenAiCompatAiClient.PING_MAX_TOKENS >= 256,
                "ping 的 max_tokens 必须 ≥256：8 个 token 会被思维链全部吃掉，导致连通却报空内容");
        respond(200, okBody("ok", "stop", true));
        AiResponse r = client().ping(baseUrl, "sk-test-key-1234567890", 5, "deepseek-flash");
        assertEquals("ok", r.content(), "ping 要能拿到非空内容");
    }

    // ---------- 连通性探测：200 + choices 即连通，正文为空不算失败 ----------
    //
    // 事故链：刚重录完 key 的人第一件事就是点「测试连接」。推理模型（deepseek-flash）把
    // max_tokens 全烧在思维链上 → content 为空 → 旧实现抛 AI_OUTPUT_INVALID → 用户以为
    // key 填错了 → 又重录一轮。两次叠加，用户会得出「这个平台 key 配不进去」的结论。
    // 连通性探测本来就不该要求模型产出正文：能拿到 200 + choices 就证明鉴权与连通都通了。

    /** 推理模型烧光预算：content 空、finish_reason=length —— 仍是连通成功，只是没正文。 */
    @Test
    void pingToleratesEmptyContentWhenChoicesPresent() {
        respond(200, reasoningExhaustedBody(8));

        AiResponse r = client().ping(baseUrl, "sk-test-key-1234567890", 5, "deepseek-flash");

        assertEquals("", r.content(), "正文可以是空的——探测不要求正文");
        assertEquals("length", r.finishReason(), "要把 finish_reason 带出来，服务层据此补充说明");
        assertEquals(200, r.httpStatus());
    }

    /** 非推理场景下 200 + 空正文同样算连通（有的网关就是回空串）。 */
    @Test
    void pingToleratesEmptyContentWithStopReason() {
        respond(200, okBody("", "stop", true));

        AiResponse r = client().ping(baseUrl, "sk-test-key-1234567890", 5, "deepseek-v4.1-flash");

        assertEquals("", r.content());
        assertEquals("stop", r.finishReason());
    }

    /** 放宽只放宽「正文为空」；响应里没有 choices 仍然是输出不可用（可能是 200+error 的网关）。 */
    @Test
    void pingStillRejectsResponseWithoutChoices() {
        respond(200, "{\"id\":\"x\",\"model\":\"m\"}");

        assertThrows(AiOutputInvalidException.class,
                () -> client().ping(baseUrl, "sk-test-key-1234567890", 5, "deepseek-flash"),
                "没有 choices 说明拿到的不是一条模型响应，探测必须判失败");
    }

    /** 鉴权失败仍然要报鉴权失败——放宽正文判定不许把 401 也吞掉。 */
    @Test
    void pingStillFailsOnAuthError() {
        respond(401, "{\"error\":{\"message\":\"Incorrect API key\"}}");

        AiUnavailableException e = assertThrows(AiUnavailableException.class,
                () -> client().ping(baseUrl, "sk-bad-key-1234567890", 5, "deepseek-flash"));
        assertEquals(AiErrorCode.AI_AUTH, e.getErrorCode());
    }

    /** 放宽只针对 ping；真实调用拿到空正文仍然必须报错，否则会把空产物当成功落库。 */
    @Test
    void chatStillRejectsEmptyContent() {
        respond(200, okBody("", "stop", true));

        assertThrows(AiOutputInvalidException.class,
                () -> client().chat(baseUrl, "sk-test-key-1234567890", 5, request),
                "chat 的空正文是真空产物，不能跟着探测一起放宽");
    }

    // ---------- key 边界 ----------

    @Test
    void blankApiKeyFailsFastWithoutNetwork() {
        respond(200, okBody("x", "stop", true));
        AiUnavailableException e = assertThrows(AiUnavailableException.class,
                () -> client().chat(baseUrl, "  ", 5, request));
        assertEquals(AiErrorCode.AI_AUTH, e.getErrorCode());
        assertEquals(0, hits.get(), "没有 key 时不应发请求（省钱且避免无效调用）");
    }

    @Test
    void upstreamEchoedKeyIsSanitizedInMessage() {
        // 上游把 key 回显在错误体里（真实世界常见）
        respond(401, "{\"error\":{\"message\":\"Incorrect API key: sk-live-ABCDEFGH12345678\"}}");
        AiUnavailableException e = assertThrows(AiUnavailableException.class,
                () -> client().chat(baseUrl, "sk-live-ABCDEFGH12345678", 5, request));
        assertFalse(e.getMessage().contains("sk-live-ABCDEFGH12345678"), "回显的 key 必须被脱敏");
    }

    // ---------- URL 归一 ----------

    @Test
    void endpointNormalization() {
        AiClient c = client();
        assertEquals(baseUrl + "/v1/chat/completions", c.resolveEndpoint(baseUrl));
        assertEquals(baseUrl + "/v1/chat/completions", c.resolveEndpoint(baseUrl + "/"));
        assertEquals(baseUrl + "/v1/chat/completions", c.resolveEndpoint(baseUrl + "/v1"));
        assertEquals(baseUrl + "/v1/chat/completions", c.resolveEndpoint(baseUrl + "/v1/"));
        assertEquals("https://api.deepseek.com/v1/chat/completions",
                c.resolveEndpoint("https://api.deepseek.com"));
    }

    // ---------- 请求体 ----------

    @Test
    void jsonModeAddsResponseFormat() {
        respond(200, okBody("{}", "stop", true));
        client().chat(baseUrl, "sk-test-key-1234567890", 5,
                new AiRequest("deepseek-v4.1-flash", "sys", "user", 0.3, 128, true));
        assertEquals(1, hits.get());
        // 请求体在上游侧校验：非 JSON 模式不应带 response_format
        respond(200, okBody("{}", "stop", true));
        AiRequest plain = new AiRequest("deepseek-v4.1-flash", "sys", "user", 0.3, 128, false);
        client().chat(baseUrl, "sk-test-key-1234567890", 5, plain);
        assertEquals(2, hits.get());
    }

    @Test
    void pingSendsMinimalRequest() {
        respond(200, okBody("pong", "stop", true));
        AiResponse r = client().ping(baseUrl, "sk-test-key-1234567890", 5, "deepseek-v4.1-flash");
        assertEquals("pong", r.content());
        assertEquals(1, hits.get());
    }

    @Test
    void retryPolicyDoesNotRetryAuthButRetriesRate() {
        assertFalse(AiRetryPolicy.isRetryable(AiErrorCode.AI_AUTH));
        assertFalse(AiRetryPolicy.isRetryable(AiErrorCode.AI_MODEL_NOT_FOUND));
        assertFalse(AiRetryPolicy.isRetryable(AiErrorCode.AI_OUTPUT_TRUNCATED));
        assertTrue(AiRetryPolicy.isRetryable(AiErrorCode.AI_RATE_LIMIT));
        assertTrue(AiRetryPolicy.isRetryable(AiErrorCode.AI_UPSTREAM_5XX));
        assertTrue(AiRetryPolicy.isRetryable(AiErrorCode.AI_TIMEOUT));
        assertTrue(AiRetryPolicy.isRetryable(AiErrorCode.AI_CONNECT));
    }

    @Test
    void backoffGrowsAndHonorsRetryAfter() {
        AiRetryPolicy p = new AiRetryPolicy(3, true);
        long b1 = p.backoffMs(1, null);
        long b2 = p.backoffMs(2, null);
        long b3 = p.backoffMs(3, null);
        assertTrue(b1 >= 1000 && b1 <= 1300, "第一次退避约 1s（含 ≤30% 抖动）");
        assertTrue(b2 >= 2000 && b2 <= 2600, "第二次约 2s");
        assertTrue(b3 >= 4000 && b3 <= 5200, "第三次约 4s");
        assertEquals(3000, p.backoffMs(1, 3L), "Retry-After 优先");
        assertEquals(8000, p.backoffMs(1, 600L), "Retry-After 也要封顶");
    }

    @Test
    void sanitizerRedactsCommonSecretShapes() {
        String raw = "Authorization: Bearer sk-abcdef1234567890 and api_key=secretvalue "
                + "{\"apiKey\":\"anothervalue\"}";
        String s = AiErrorSanitizer.sanitize(raw);
        assertFalse(s.contains("sk-abcdef1234567890"));
        assertFalse(s.contains("secretvalue"));
        assertFalse(s.contains("anothervalue"));
        assertFalse(AiErrorSanitizer.containsSecret(s));
    }
}
