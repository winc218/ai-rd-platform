package com.bank.aird.ai;

import com.bank.aird.dto.ai.ModelConfigTestVO;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.service.ModelConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 「测试连接」的文案必须是<b>四档</b>，不是两档。
 *
 * <p><b>这里原来有过什么</b>：一个三元表达式
 * {@code truncated || content == null || content.isBlank() ? "连通正常；本次探测达到 token 上限…" : "连通正常"}。
 * 它把三种完全不同的原因压成同一句话：
 * <ul>
 *   <li>模型写着写着被 {@code max_tokens} 砍断（{@code finish_reason=length}）—— 加预算能救；</li>
 *   <li>模型自己认为说完了，就是一个字没写（{@code finish_reason=stop}）—— 加预算救不了；</li>
 *   <li>上游压根没回 {@code finish_reason} —— 问题在网关，不在预算。</li>
 * </ul>
 * 三句话都说成「达到 token 上限」，等于把后两种情形的排查方向指向预算，而那是错的。
 *
 * <p>更关键的是：<b>「连通正常」这四个字后面没有跟着任何可执行的下一步</b>。
 * 用户看到「连通正常」就去跑 ③ 预评审，然后拿到一个空产物，回来报「平台坏了」——
 * 这正是这条消息当初要解决的问题，而它在两档版本里依然存在。
 */
class AiRuntimeStatusFourTierMessageTest {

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

    /** 第一档：有正文 = 真的正常。这一档不许出现任何「异常」措辞，否则每一档都变成警告就等于没有分档。 */
    @Test
    @DisplayName("第一档：正文正常 → 只说连通正常")
    void tierOneNormalContent() {
        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp("hello", "stop"));

        ModelConfigTestVO vo = service.test(1L);

        assertTrue(vo.ok());
        assertEquals("连通正常", vo.message(),
                "有正文却说别的，会让「到底通没通」重新变成需要解读的事");
        assertFalse(vo.message().contains("未产出正文"));
        assertFalse(vo.message().contains("token 上限"));
    }

    /** 第二档：被 max_tokens 砍断 = 加预算能救。必须点出 length，且给出「空产物」这个后果。 */
    @Test
    @DisplayName("第二档：finish_reason=length → 说明是达到 token 上限，并提示真实调用可能拿到空产物")
    void tierTwoTruncated() {
        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp("", "length"));

        ModelConfigTestVO vo = service.test(1L);

        assertTrue(vo.ok(), "连通了就是连通了，不能因为模型没写正文就报失败");
        assertNull(vo.errorCode(), "不是失败，不许带 errorCode");
        assertTrue(vo.message().contains("连通正常"), "开头要明确是连通的");
        assertTrue(vo.message().contains("token 上限"), "截断必须点名 token 预算");
        assertTrue(vo.message().contains("模型未产出正文"), "要让人看见「这次一个字的正文都没有」");
        assertTrue(vo.message().contains("真实调用可能拿到空产物"),
                "只说「仅验证了鉴权与连通性」，用户仍然不知道下一步该担心什么");
    }

    /** 第三档：上游自己说 stop 却没写正文 = 加预算救不了，问题在模型/网关。这一档不许说成截断。 */
    @Test
    @DisplayName("第三档：finish_reason=stop 且正文为空 → 不许说成 token 上限")
    void tierThreeStoppedWithoutContent() {
        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp("", "stop"));

        ModelConfigTestVO vo = service.test(1L);

        assertTrue(vo.ok());
        assertTrue(vo.message().contains("模型未产出正文"));
        assertTrue(vo.message().contains("stop"),
                "必须把上游原话（stop）摆出来，否则用户无法判断该调预算还是该找网关");
        assertFalse(vo.message().contains("token 上限"),
                "上游说「我说完了」，把它说成「被砍断」是把排查方向指向错误的地方");
    }

    /** 第四档：上游没回 finish_reason = 连「说完了没有」都不知道。这一档必须点名字段缺失。 */
    @Test
    @DisplayName("第四档：finish_reason 缺失 → 点名上游没返回这个字段")
    void tierFourMissingFinishReason() {
        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp("", null));

        ModelConfigTestVO vo = service.test(1L);

        assertTrue(vo.ok());
        assertTrue(vo.message().contains("上游未返回 finish_reason"),
                "字段缺失是网关问题，不能含糊成「模型没写」");
        assertTrue(vo.message().contains("模型未产出正文"));
        assertFalse(vo.message().contains("token 上限"));
    }

    /** 空白串（不是 null）也算没正文，但不该被当成「缺失 finish_reason」。 */
    @Test
    @DisplayName("空白正文 + stop 仍走第三档，不是第四档")
    void blankContentWithStopIsTierThree() {
        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp("   ", "stop"));

        ModelConfigTestVO vo = service.test(1L);

        assertTrue(vo.ok());
        assertTrue(vo.message().contains("模型未产出正文"));
        assertFalse(vo.message().contains("上游未返回 finish_reason"),
                "finish_reason=stop 是有的，不能说成缺失");
    }

    /** 四档必须两两不同——否则「分档」只是四句一样的话。 */
    @Test
    @DisplayName("四档文案两两不同，不许有两档写出同一句话")
    void fourTiersAreMutuallyDistinct() {
        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp("hello", "stop"));
        String tier1 = service.test(1L).message();

        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp("", "length"));
        String tier2 = service.test(1L).message();

        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp("", "stop"));
        String tier3 = service.test(1L).message();

        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp("", null));
        String tier4 = service.test(1L).message();

        assertNotNull(tier1);
        assertFalse(tier1.equals(tier2), "第一档与第二档文案相同");
        assertFalse(tier2.equals(tier3), "第二档与第三档文案相同 —— 截断与空产出是两种问题");
        assertFalse(tier3.equals(tier4), "第三档与第四档文案相同 —— 说是与没说也是两种问题");
        assertFalse(tier2.equals(tier4), "第二档与第四档文案相同");
    }
}
