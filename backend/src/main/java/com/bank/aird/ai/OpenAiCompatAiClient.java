package com.bank.aird.ai;

import com.bank.aird.common.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OpenAI 兼容协议客户端（{@code POST {baseUrl}/chat/completions}，{@code stream=false}）。
 *
 * <p><b>三个不变量（改动前先想清楚）</b>：</p>
 * <ol>
 *   <li><b>key 不落日志、不进异常消息</b>：本类不打印 header 与请求体；所有对外文本过
 *       {@link AiErrorSanitizer}；{@code RuntimeException} 兜底也不带原始请求对象。</li>
 *   <li><b>错误必须可区分</b>：401/403、404、400、429、5xx、连接失败、超时、结构不可读，
 *       各自抛带 {@link AiErrorCode} 的异常，文案直接给用户看（方案 §3.3）。</li>
 *   <li><b>超时按配置走</b>：连接 10s；读/写/call 取 {@code ModelConfig.timeout}（默认 60），
 *       {@code callTimeout = timeout + 15s}。共享的 {@code okHttpClient} 只当模板，
 *       每次调用 {@code newBuilder()} 派生，不改共享实例。</li>
 * </ol>
 */
@Component
public class OpenAiCompatAiClient implements AiClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatAiClient.class);

    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    /** 连通性检查的 max_tokens：推理模型的思维链需要余量（见 {@link #ping} 的说明）。 */
    static final int PING_MAX_TOKENS = 256;

    /** 连接超时（秒）。 */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    /** callTimeout 相对读超时的余量（秒）。 */
    private static final int CALL_TIMEOUT_MARGIN_SECONDS = 15;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final OkHttpClient template;

    public OpenAiCompatAiClient(OkHttpClient okHttpClient) {
        this.template = okHttpClient;
    }

    /**
     * baseURL 归一：{@code https://api.deepseek.com} 与 {@code https://api.deepseek.com/v1}
     * 两种写法都拼成 {@code .../v1/chat/completions}。
     */
    @Override
    public String resolveEndpoint(String baseUrl) {
        String base = baseUrl == null ? "" : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.isEmpty()) {
            throw new AiUnavailableException(AiErrorCode.AI_CONNECT,
                    "模型服务 Base URL 未配置，请到「AI 模型配置」补充", false);
        }
        if (base.endsWith("/v1")) {
            return base + "/chat/completions";
        }
        return base + "/v1/chat/completions";
    }

    @Override
    public AiResponse chat(String baseUrl, String apiKey, int timeoutSeconds, AiRequest request) {
        // 真实调用必须有正文：空 content 就是空产物，落库会让下游把"没生成"当"生成成功"。
        return send(baseUrl, apiKey, timeoutSeconds, request, true);
    }

    /**
     * 连通性检查：<b>HTTP 200 且有 choices 即连通，正文为空不算失败</b>。
     *
     * <p>判定放宽只针对探测，理由有三条：</p>
     * <ol>
     *   <li>探测的目的是验证「地址对、鉴权通、能拿到一条合法响应」，不要求模型产出正文；</li>
     *   <li>推理模型（{@code deepseek-flash}）的思维链长度没有上界，{@code max_tokens} 调多大
     *       都只是把失败概率后移，靠加预算治不了；</li>
     *   <li>失败代价极高：用户刚重录完 key 就去点「测试连接」，看到 {@code AI_OUTPUT_INVALID}
     *       会以为 key 填错、再重录一轮，最后得出「这个平台 key 配不进去」。</li>
     * </ol>
     *
     * <p>但「没有 choices」仍然判失败——那说明拿到的不是一条模型响应（有的网关 200 + error）。</p>
     */
    @Override
    public AiResponse ping(String baseUrl, String apiKey, int timeoutSeconds, String model) {
        AiRequest probe = new AiRequest(model, null, "ping", 0.0, PING_MAX_TOKENS, false);
        return send(baseUrl, apiKey, timeoutSeconds, probe, false);
    }

    /**
     * 发一次 chat/completions。
     *
     * @param requireContent 是否要求正文非空：{@code chat} 为 {@code true}（空正文是事故），
     *                       {@code ping} 为 {@code false}（空正文只说明模型没产出，不影响连通判定）
     */
    private AiResponse send(String baseUrl, String apiKey, int timeoutSeconds,
                            AiRequest request, boolean requireContent) {
        if (apiKey == null || apiKey.isBlank()) {
            // 与 401 同一类：配置了真实模型但没 key —— 明确报鉴权失败，不静默降级成 Mock
            throw new AiUnavailableException(AiErrorCode.AI_AUTH,
                    "模型服务鉴权失败：请到「AI 模型配置」检查 API Key 是否有效", false);
        }
        String endpoint = resolveEndpoint(baseUrl);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", request.model());
        body.put("messages", java.util.List.of(
                Map.of("role", "system", "content", nullSafe(request.systemPrompt())),
                Map.of("role", "user", "content", nullSafe(request.userContent()))));
        body.put("temperature", request.temperature());
        body.put("max_tokens", request.maxTokens());
        body.put("stream", false);
        if (request.jsonMode()) {
            body.put("response_format", Map.of("type", "json_object"));
        }
        String payload = JsonUtil.toJson(body);
        return execute(endpoint, apiKey, timeoutSeconds, payload, requireContent);
    }

    // ---------- 内部 ----------

    private AiResponse execute(String endpoint, String apiKey, int timeoutSeconds,
                               String payload, boolean requireContent) {
        int timeout = timeoutSeconds > 0 ? timeoutSeconds : 60;
        OkHttpClient client = template.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .readTimeout(Duration.ofSeconds(timeout))
                .writeTimeout(Duration.ofSeconds(timeout))
                .callTimeout(Duration.ofSeconds((long) timeout + CALL_TIMEOUT_MARGIN_SECONDS))
                // 重试由 AiRetryPolicy 统一管，避免 OkHttp 在 408/503 上抢先重试导致次数算错
                .retryOnConnectionFailure(false)
                .build();

        Request req = new Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .post(RequestBody.create(payload, JSON))
                .build();

        // 真实调用开始时刻：必须在发请求之前取，留痕的 started_at 用它。
        // 若在留痕写入时取 now()，一次 22 秒的调用会看起来只花了 1 毫秒（真实事故）。
        java.time.Instant callStart = java.time.Instant.now();
        long start = System.currentTimeMillis();
        try (Response response = client.newCall(req).execute()) {
            long latency = System.currentTimeMillis() - start;
            int status = response.code();
            String text = bodyText(response);
            if (!response.isSuccessful()) {
                throw classify(status, text, latency);
            }
            return parseSuccess(text, status, latency, callStart, requireContent);
        } catch (SocketTimeoutException e) {
            throw new AiUnavailableException(AiErrorCode.AI_TIMEOUT,
                    "模型服务响应超时（" + timeout + "s），已自动重试仍失败，请稍后再试", true);
        } catch (IOException e) {
            // IOException 的 message 可能带 URL（含 query），统一脱敏后再抛
            log.warn("AI 上游连接失败：{}", AiErrorSanitizer.sanitize(e.getMessage()));
            throw new AiUnavailableException(AiErrorCode.AI_CONNECT,
                    "无法连接模型服务，请检查 Base URL 与网络", true);
        } catch (AiUnavailableException | AiOutputInvalidException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("AI 调用异常：{}", AiErrorSanitizer.sanitize(e.getClass().getSimpleName()
                    + ": " + e.getMessage()));
            throw new AiUnavailableException(AiErrorCode.AI_UNKNOWN,
                    "模型服务调用异常，请稍后再试", false);
        }
    }

    /** 按 HTTP 状态与响应体分类（方案 §3.3 的错误表逐行对应）。 */
    private AiUnavailableException classify(int status, String text, long latencyMs) {
        String upstream = AiErrorSanitizer.sanitize(upstreamMessage(text));
        log.warn("AI 上游返回 HTTP {}（{}ms）：{}", status, latencyMs, upstream);
        if (status == 401 || status == 403) {
            return new AiUnavailableException(AiErrorCode.AI_AUTH,
                    "模型服务鉴权失败（HTTP " + status + "）：请到「AI 模型配置」检查 API Key 是否有效", false);
        }
        if (status == 404) {
            return new AiUnavailableException(AiErrorCode.AI_MODEL_NOT_FOUND,
                    "模型在服务端不存在或未开通（HTTP " + status + "），请核对模型名", false);
        }
        if (status == 429) {
            return new AiUnavailableException(AiErrorCode.AI_RATE_LIMIT,
                    "模型服务限流（HTTP " + status + "），已自动重试仍失败，请稍后再试", true);
        }
        if (status >= 500) {
            return new AiUnavailableException(AiErrorCode.AI_UPSTREAM_5XX,
                    "模型服务异常（HTTP " + status + "），已自动重试仍失败", true);
        }
        if (status == 400) {
            // 上游偶尔用 400 表示"模型不存在"，body 里有线索时按模型错误报，更可操作
            if (upstream != null && upstream.toLowerCase().contains("model")) {
                return new AiUnavailableException(AiErrorCode.AI_MODEL_NOT_FOUND,
                        "模型在服务端不存在或未开通（HTTP " + status + "），请核对模型名", false);
            }
            return new AiUnavailableException(AiErrorCode.AI_BAD_REQUEST,
                    "模型服务拒绝了请求（HTTP " + status + "，参数不合法），请检查模型名与参数", false);
        }
        return new AiUnavailableException(AiErrorCode.AI_BAD_REQUEST,
                "模型服务返回异常状态（HTTP " + status + "）", false);
    }

    /** 2xx：取 {@code choices[0].message.content} 与 usage。结构不可读时抛 502。 */
    private AiResponse parseSuccess(String text, int status, long latencyMs,
                                    java.time.Instant callStart, boolean requireContent) {
        JsonNode root;
        try {
            root = MAPPER.readTree(text);
        } catch (Exception e) {
            throw new AiOutputInvalidException("模型服务返回了非 JSON 响应，无法解析");
        }
        JsonNode choices = root.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            // 有的网关在错误时回 200 + error 字段，同样按"输出不可用"处理
            String upstream = AiErrorSanitizer.sanitize(root.path("error").path("message").asText(null));
            throw new AiOutputInvalidException(upstream != null && !upstream.isBlank()
                    ? "模型服务返回错误：" + upstream
                    : "模型服务响应里没有 choices，无法解析");
        }
        JsonNode choice = choices.get(0);
        JsonNode message = choice.path("message");
        String content = message.path("content").asText(null);
        String finishReason = choice.path("finish_reason").asText(null);
        String reasoning = message.path("reasoning_content").asText(null);

        if (content == null || content.isBlank()) {
            boolean hasReasoning = reasoning != null && !reasoning.isBlank();
            if (!requireContent) {
                // 连通性探测：正文为空只说明模型这次没产出，不影响「地址对、鉴权通、能拿到合法响应」。
                // 记一行 INFO 便于排障，但不判失败——放宽判定的理由见 ping 的 javadoc。
                log.info("连通性探测：HTTP {} 但正文为空（finish_reason={}，reasoning 长度={}）。"
                                + "探测只验证鉴权与连通，正文为空不算失败。",
                        status, finishReason, hasReasoning ? reasoning.length() : 0);
            } else {
                // 推理模型专用诊断：content 空但 reasoning_content 非空，说明思维链吃掉了整个预算。
                // 这条 WARN 是排障入口（脱敏、只记长度，不记内容本体）。
                if ("length".equalsIgnoreCase(finishReason) && hasReasoning) {
                    Integer reasoningTokens = reasoningTokensOf(root);
                    log.warn("模型输出被推理过程耗尽：finish_reason=length，reasoning_content 长度={}，"
                                    + "reasoning_tokens={}，content 为空。请提高 max_tokens 或改用非推理模型。",
                            reasoning.length(), reasoningTokens);
                    throw new AiOutputInvalidException(
                            "输出被截断：推理模型消耗了全部 max_tokens（思维链 " + reasoning.length()
                                    + " 字符），未产出正文。请提高 max_tokens 上限后重试");
                }
                if ("length".equalsIgnoreCase(finishReason)) {
                    throw new AiOutputInvalidException("输出被截断：模型在产出正文前达到 max_tokens 上限，请提高上限后重试");
                }
                if (hasReasoning) {
                    log.warn("模型只返回了推理内容、没有正文（finish_reason={}，reasoning 长度={}）",
                            finishReason, reasoning.length());
                    throw new AiOutputInvalidException(
                            "模型只返回了推理过程、没有产出正文，请提高 max_tokens 或调整 prompt 后重试");
                }
                throw new AiOutputInvalidException("模型返回内容为空，请重试或检查 prompt");
            }
        }
        JsonNode usage = root.path("usage");
        return new AiResponse(
                content == null ? "" : content,
                usage.hasNonNull("prompt_tokens") ? usage.get("prompt_tokens").asInt() : null,
                usage.hasNonNull("completion_tokens") ? usage.get("completion_tokens").asInt() : null,
                finishReason,
                root.path("id").asText(null),
                root.path("model").asText(null),
                status, latencyMs, callStart, reasoningTokensOf(root));
    }

    /** 取 {@code usage.completion_tokens_details.reasoning_tokens}（可空；仅用于诊断日志）。 */
    private Integer reasoningTokensOf(JsonNode root) {
        JsonNode details = root.path("usage").path("completion_tokens_details");
        if (details.hasNonNull("reasoning_tokens")) {
            return details.get("reasoning_tokens").asInt();
        }
        return null;
    }

    /** 读响应体（异常时返回空串，绝不因读 body 失败掩盖原始状态码）。 */
    private String bodyText(Response response) {
        try (ResponseBody body = response.body()) {
            return body == null ? "" : body.string();
        } catch (IOException e) {
            return "";
        }
    }

    /** 尽力从上游错误体里取 message（OpenAI 与常见网关的 {@code error.message}）。 */
    private String upstreamMessage(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            JsonNode root = MAPPER.readTree(text);
            String msg = root.path("error").path("message").asText(null);
            if (msg == null || msg.isBlank()) {
                msg = root.path("message").asText(null);
            }
            return (msg == null || msg.isBlank()) ? text : msg;
        } catch (Exception e) {
            return text;
        }
    }

    private String nullSafe(String s) {
        return s == null ? "" : s;
    }
}
