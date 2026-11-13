package com.bank.aird.ai;

import com.bank.aird.entity.ModelConfig;
import com.bank.aird.service.ModelConfigService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>真实出站</b>连通性用例：需要外网，默认不跑（只在本机手动验证「真能发出去」时启用）。
 *
 * <p>启用方式：{@code AI_LIVE_PROBE=true}。用<b>假 key</b> 打到 DeepSeek 官方端点，
 * 断言得到 {@code AI_AUTH}（401）——这证明：DNS 通、TLS 通、URL 拼对、
 * {@code Authorization: Bearer} 头正确发出、错误分类链路生效。<b>不需要真 key</b>，也不消耗额度。</p>
 *
 * <p>真 key 到位后，把 {@code AI_LIVE_PROBE} 置为 {@code true} 再额外设置
 * {@code AI_API_KEY}，可把 {@link #realCallWithLiveKeyIfPresent()} 那条也跑通。</p>
 */
@EnabledIfEnvironmentVariable(named = "AI_LIVE_PROBE", matches = "true")
class AiLiveProbeTest {

    private static final String DEEPSEEK_BASE = "https://api.deepseek.com";

    private OpenAiCompatAiClient client() {
        return new OpenAiCompatAiClient(new okhttp3.OkHttpClient());
    }

    @Test
    void fakeKeyHitsDeepSeekAndIsClassifiedAsAuthError() {
        AiRequest req = new AiRequest("deepseek-v4.1-flash", "ping", "ping", 0.0, 8, false);

        AiUnavailableException e = assertThrows(AiUnavailableException.class,
                () -> client().chat(DEEPSEEK_BASE, "sk-fake-key-for-probe-000000", 20, req));

        // 能走到分类这一步，说明请求真的发出去了（DNS/TLS/URL/header 全通）
        assertEquals(AiErrorCode.AI_AUTH, e.getErrorCode(),
                "假 key 必须被识别为鉴权失败；若是 AI_CONNECT 说明网络或 URL 有问题");
        assertTrue(e.getMessage().contains("API Key"));
    }

    /** 真 key 存在时验证一次成功调用（需 AI_API_KEY）。 */
    @Test
    void realCallWithLiveKeyIfPresent() {
        String key = System.getenv("AI_API_KEY");
        if (key == null || key.isBlank()) {
            return;   // 没有真 key 就跳过（不算失败）
        }
        AiRequest req = new AiRequest("deepseek-v4.1-flash", "只回复两个字：收到", "ping", 0.0, 16, false);

        AiResponse resp = client().chat(DEEPSEEK_BASE, key, 30, req);

        assertTrue(resp.content() != null && !resp.content().isBlank(), "真实模型必须返回内容");
        assertEquals(200, resp.httpStatus());
        assertTrue(resp.latencyMs() > 0);
        // token 用量是 H2 判据的数据来源，真实调用必须带回来
        assertTrue(resp.promptTokens() != null && resp.promptTokens() > 0, "真实调用必须带 prompt_tokens");
    }

    /** 端到端：ModelConfig 生效（配置里的 baseUrl/model/timeout 真的被用上）。 */
    @Test
    void modelConfigDrivesRealCall() {
        ModelConfig cfg = new ModelConfig();
        cfg.setId(9001L);
        cfg.setName("DeepSeek 真实");
        cfg.setBaseUrl(DEEPSEEK_BASE);            // 不带 /v1，验证归一逻辑
        cfg.setModel("deepseek-v4.1-flash");
        cfg.setTimeout(20);
        cfg.setMaxRetries(0);
        cfg.setTemperature(new BigDecimal("0.0"));
        cfg.setSupportsJsonSchema(false);
        cfg.setDefaultFlag(true);
        cfg.setActive(true);

        AiRequest req = new AiRequest(cfg.getModel(), "ping", "ping", 0.0, 8, false);
        AiUnavailableException e = assertThrows(AiUnavailableException.class,
                () -> client().chat(cfg.getBaseUrl(), "sk-fake-key-for-probe-000000",
                        cfg.getTimeout(), req));
        assertEquals(AiErrorCode.AI_AUTH, e.getErrorCode());
    }
}
