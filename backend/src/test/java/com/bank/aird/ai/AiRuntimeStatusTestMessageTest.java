package com.bank.aird.ai;

import com.bank.aird.dto.ai.ModelConfigTestVO;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.service.ModelConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 「测试连接」这条链路的文案契约。
 *
 * <p>事故链（真实发生）：推理模型把 {@code max_tokens} 全烧在思维链上 → {@code content=""} →
 * 旧实现抛 {@code AI_OUTPUT_INVALID} → 用户以为 key 填错，重录一轮 → 最后得出「这个平台
 * key 配不进去」。客户端侧已改成「200 + choices 即连通」（{@code OpenAiCompatAiClientTest}），
 * 这一层负责<b>把「连通了但没正文」这件事说清楚</b>，而不是笼统报「连通正常」让人以为模型好好的。</p>
 */
class AiRuntimeStatusTestMessageTest {

    private ModelConfigService modelConfigService;
    private AiClient aiClient;
    private AiRuntimeStatusService service;
    private ModelConfig cfg;

    @BeforeEach
    void setUp() {
        modelConfigService = mock(ModelConfigService.class);
        aiClient = mock(AiClient.class);
        service = new AiRuntimeStatusService(mock(AiModeService.class), modelConfigService, aiClient);
        cfg = new ModelConfig();
        cfg.setId(1L);
        cfg.setName("DeepSeek 真实网关");
        cfg.setBaseUrl("https://api.deepseek.com");
        cfg.setModel("deepseek-flash");
        cfg.setApiKeyEnc("enc");
        cfg.setTimeout(60);
        when(modelConfigService.getOrThrow(1L)).thenReturn(cfg);
        when(modelConfigService.decryptApiKey("enc")).thenReturn("sk-test-key-1234567890");
    }

    private static AiResponse resp(String content, String finishReason) {
        return new AiResponse(content, 5, 8, finishReason, "id", "deepseek-flash",
                200, 120L, java.time.Instant.now(), null);
    }

    /** 有正文：正常报连通。 */
    @Test
    void normalContentSaysConnected() {
        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp("hello", "stop"));

        ModelConfigTestVO vo = service.test(1L);

        assertTrue(vo.ok());
        assertEquals("连通正常", vo.message());
    }

    /** 触及 token 上限、没有正文：仍是 ok，但必须说明「只验证了鉴权与连通性」。 */
    @Test
    void truncatedProbeStaysOkButSaysWhatWasVerified() {
        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp("", "length"));

        ModelConfigTestVO vo = service.test(1L);

        assertTrue(vo.ok(), "连通了就是连通了，不能因为模型没写正文就报失败");
        assertNull(vo.errorCode(), "不是失败，不许带 errorCode");
        assertTrue(vo.message().contains("连通正常"), "开头要明确是连通的");
        assertTrue(vo.message().contains("仅验证了鉴权与连通性"),
                "必须说清这次只验证了什么，否则用户会以为模型能正常产出");
    }

    /** 空正文但 finish_reason=stop：同样不判失败，也不谎称一切正常。 */
    @Test
    void emptyContentWithStopReasonIsNotAFailure() {
        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp("", "stop"));

        ModelConfigTestVO vo = service.test(1L);

        assertTrue(vo.ok());
        assertTrue(vo.message().contains("仅验证了鉴权与连通性"));
    }

    /** 空白串（不是 null）也要按「没有正文」处理，别因为 isBlank 判断漏掉掉进「连通正常」。 */
    @Test
    void blankContentIsTreatedAsEmpty() {
        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp("   ", "stop"));

        ModelConfigTestVO vo = service.test(1L);

        assertTrue(vo.ok());
        assertTrue(vo.message().contains("仅验证了鉴权与连通性"));
    }

    /** 鉴权失败仍然是失败，文案走分类好的中文，不许被上面的放宽吞掉。 */
    @Test
    void authFailureStillFails() {
        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenThrow(new AiUnavailableException(AiErrorCode.AI_AUTH,
                        "模型服务鉴权失败（HTTP 401）：请到「AI 模型配置」检查 API Key 是否有效", false));

        ModelConfigTestVO vo = service.test(1L);

        assertFalse(vo.ok());
        assertEquals(AiErrorCode.AI_AUTH.name(), vo.errorCode());
        assertTrue(vo.message().contains("鉴权失败"));
    }
}
