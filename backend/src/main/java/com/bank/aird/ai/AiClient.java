package com.bank.aird.ai;

/**
 * OpenAI 兼容协议客户端（唯一实现：{@link OpenAiCompatAiClient}）。
 *
 * <p>职责边界：只负责"把请求发出去、把响应/错误拿回来并分类"。<b>不做</b>重试、
 * <b>不做</b>解析、<b>不做</b>留痕——那些分别属于 {@link AiRetryPolicy}、门面与 Recorder。
 * 这样客户端可以被 {@code MockWebServer} 精确测到每一个 HTTP 分支。</p>
 */
public interface AiClient {

    /**
     * 发一次 chat/completions。
     *
     * @param baseUrl 配置的 Base URL（带不带 {@code /v1} 都支持）
     * @param apiKey  明文 key（调用方保证只在本次调用期间存在，用完即弃）
     * @param timeoutSeconds 读超时（秒）
     * @param request 请求体
     * @return 成功响应（2xx 且结构可读）
     * @throws AiUnavailableException 上游不可用（鉴权/限流/5xx/超时/连接失败），已分类
     * @throws AiOutputInvalidException 上游 2xx 但响应结构不可读（无 choices / 无 content）
     */
    AiResponse chat(String baseUrl, String apiKey, int timeoutSeconds, AiRequest request);

    /** 归一后的完整 URL（供测试与排障展示；调用前即可算）。 */
    String resolveEndpoint(String baseUrl);

    /** 最小连通性测试（{@code ping}/8 token），供「测试连接」按钮用；失败抛已分类异常。 */
    AiResponse ping(String baseUrl, String apiKey, int timeoutSeconds, String model);
}
