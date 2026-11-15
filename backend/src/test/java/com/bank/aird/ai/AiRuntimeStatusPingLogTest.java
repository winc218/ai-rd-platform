package com.bank.aird.ai;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bank.aird.dto.ai.ModelConfigTestVO;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.service.ModelConfigService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 「测试连接」跑完之后必须留下可查的痕迹。
 *
 * <p>事故链（真实发生三次，同一个形状）：PING 的 {@code message} 被前端丢掉、{@code stats()}
 * 零调用点、{@code AiExecutionsCard} 那一格——<b>一个值算对了，但没有任何地方能查</b>。
 * mock 测试量的是「message 算得对不对」，回答不了「跑完之后还剩什么」；
 * 用户下次再问「到底通没通」时，唯一能翻的就是日志。</p>
 *
 * <p>这条日志因此必须带三个可核对的事实：<b>finishReason</b>（模型是自然停还是撞上限）、
 * <b>正文长度</b>（空正文是这次事故的根因，必须能一眼看见）、<b>耗时</b>。
 * 并且<b>不许记正文本身</b>——那是模型输出，可能含业务数据，日志不是它的去处。</p>
 */
class AiRuntimeStatusPingLogTest {

    private ModelConfigService modelConfigService;
    private AiClient aiClient;
    private AiRuntimeStatusService service;
    private ModelConfig cfg;
    private Logger logger;
    private ListAppender<ILoggingEvent> appender;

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

        logger = (Logger) LoggerFactory.getLogger(AiRuntimeStatusService.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        appender.stop();
    }

    private static AiResponse resp(String content, String finishReason) {
        return new AiResponse(content, 5, 8, finishReason, "id", "deepseek-flash",
                200, 120L, java.time.Instant.now(), null);
    }

    private String allLogText() {
        List<ILoggingEvent> events = appender.list;
        StringBuilder sb = new StringBuilder();
        for (ILoggingEvent e : events) {
            sb.append(e.getFormattedMessage()).append('\n');
        }
        return sb.toString();
    }

    /** 成功探测：必须留下 finishReason、正文长度、耗时三样。 */
    @Test
    @DisplayName("ping 成功后必须打一行日志，含 finishReason、正文长度、耗时")
    void successfulPingLogsFinishReasonLengthAndElapsed() {
        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp("hello", "stop"));

        ModelConfigTestVO vo = service.test(1L);

        String logText = allLogText();
        assertTrue(vo.ok(), "前置条件：这一次探测是成功的");
        assertFalse(appender.list.isEmpty(), "ping 跑完了却一行日志都没有 —— 下次再问「到底通没通」时无处可查");
        assertTrue(logText.contains("stop"), "日志里必须有 finishReason（stop/length 决定「自然停」还是「撞上限」）：\n" + logText);
        assertTrue(logText.contains("5"), "日志里必须有正文长度（空正文是本次事故根因，长度必须一眼可读）：\n" + logText);
        assertTrue(logText.matches("(?s).*latencyMs=\\d+.*"), "日志里必须有耗时（latencyMs=<数字>）：\n" + logText);
    }

    /** 空正文 + 撞上限：这是真事故那一次的形态，也必须能被日志区分出来。 */
    @Test
    @DisplayName("空正文 + finishReason=length 时，日志必须显示长度 0 与 length，而不是含混过去")
    void emptyContentProbeIsDistinguishableInLog() {
        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp("", "length"));

        service.test(1L);

        String logText = allLogText();
        assertTrue(logText.contains("length"), "日志里必须出现 length：\n" + logText);
        assertTrue(logText.matches("(?s).*(len|长度)?\\s*[=:：]?\\s*0.*"), "日志里必须能读出正文长度是 0：\n" + logText);
    }

    /** 反向控制：日志不许把模型正文本身写进去。 */
    @Test
    @DisplayName("日志不得包含模型正文——日志不是模型输出的去处")
    void logMustNotContainModelBody() {
        String body = "SENSITIVE-BODY-MARKER-9f3a";
        when(aiClient.ping(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(resp(body, "stop"));

        service.test(1L);

        String logText = allLogText();
        assertFalse(logText.contains(body),
                "日志里出现了模型正文本身，可能泄露业务数据；只许记长度，不许记内容：\n" + logText);
    }
}
