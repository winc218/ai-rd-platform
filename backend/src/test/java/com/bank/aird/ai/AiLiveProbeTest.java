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
 *
 * <h3>模型名必须写对：{@code deepseek-flash}，不是 {@code deepseek-v4.1-flash}</h3>
 *
 * <p>DeepSeek 只认 {@code deepseek-flash} 与 {@code deepseek-v4-pro}；{@code deepseek-v4.1-flash}
 * 是<b>显示名</b>，当 API id 传过去会被 400 拒掉：「The supported API model names are
 * deepseek-flash, deepseek-v4-pro, but you passed deepseek-v4.1-flash」。</p>
 *
 * <p><b>注意假 key 那几条用例查不出这个错</b>：鉴权在模型名校验<b>之前</b>。实测用假 key
 * 分别传 {@code deepseek-v4.1-flash} 与 {@code deepseek-flash}，两次都是 401
 * （`Authentication Fails, Your api key ... is invalid`），完全一样。所以「假 key 拿到 401」
 * 只证明请求发得出去，<b>不证明模型名对</b>——别据此推断模型名可用。能查出模型名写错的
 * 只有 {@link #realCallWithLiveKeyIfPresent()}（需要真 key，因此它才是唯一有意义的
 * 端到端探测）。</p>
 */
@EnabledIfEnvironmentVariable(named = "AI_LIVE_PROBE", matches = "true")
class AiLiveProbeTest {

    private static final String DEEPSEEK_BASE = "https://api.deepseek.com";

    /** API id，不是显示名。见类注释：传显示名会被 400 拒。 */
    private static final String DEEPSEEK_MODEL = "deepseek-flash";

    /** 故意写错的模型名，只用于验证「上游确实会拒它」这一行为本身。 */
    private static final String WRONG_MODEL = "deepseek-v4.1-flash";

    private OpenAiCompatAiClient client() {
        return new OpenAiCompatAiClient(new okhttp3.OkHttpClient());
    }

    @Test
    void fakeKeyHitsDeepSeekAndIsClassifiedAsAuthError() {
        AiRequest req = new AiRequest(DEEPSEEK_MODEL, "ping", "ping", 0.0, 8, false);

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
        AiRequest req = new AiRequest(DEEPSEEK_MODEL, "只回复两个字：收到", "ping", 0.0, 16, false);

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
        cfg.setModel(DEEPSEEK_MODEL);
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

    /**
     * 钉住那个会误导读者的判断：<b>假 key 查不出模型名写错</b>。
     *
     * <p>鉴权先于模型名校验，所以假 key 无论带对名字还是错名字，上游都只回 401。这条测试
     * 把两种名字各打一次并断言<b>错误码相同</b>，用来防止以后有人从「假 key 探测通过」
     * 推出「模型名可用」——那正是这次真实冒烟之前踩过的坑。</p>
     *
     * <p>它<b>不</b>断言写错名字会失败（假 key 下不会），只在真 key 那条用例里才会体现。
     * 这样写是刻意的：编一个「假 key 下模型名错就 400」的断言，跑起来会红，然后被删掉，
     * 或者被改成永远成立的空断言。</p>
     */
    @Test
    void fakeKeyCannotDetectWrongModelName() {
        AiRequest right = new AiRequest(DEEPSEEK_MODEL, "ping", "ping", 0.0, 8, false);
        AiRequest wrong = new AiRequest(WRONG_MODEL, "ping", "ping", 0.0, 8, false);

        AiUnavailableException e1 = assertThrows(AiUnavailableException.class,
                () -> client().chat(DEEPSEEK_BASE, "sk-fake-key-for-probe-000000", 20, right));
        AiUnavailableException e2 = assertThrows(AiUnavailableException.class,
                () -> client().chat(DEEPSEEK_BASE, "sk-fake-key-for-probe-000000", 20, wrong));

        assertEquals(AiErrorCode.AI_AUTH, e1.getErrorCode());
        assertEquals(AiErrorCode.AI_AUTH, e2.getErrorCode(),
                "假 key 下模型名写错也是 401：鉴权先于模型名校验，所以这条路查不出名字问题");
    }
}
