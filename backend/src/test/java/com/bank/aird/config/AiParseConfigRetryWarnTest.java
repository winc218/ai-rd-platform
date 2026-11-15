package com.bank.aird.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.StandardEnvironment;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 配置回退必须留痕：配了键却没配对的阶段，要在日志里说出来，而不是静默用默认值。
 *
 * <p><b>这里原来有过什么</b>：一个静默的 {@code return Math.max(0, defaultMaxRetries)}。
 * 阶段键拼错（{@code spec_review} vs {@code spec-review}）不会报错，只会拿到默认值 3，
 * 而 3 恰好是一个「看起来正常」的数字——于是「我配了 5」和「我没配上」在运行时完全一样。
 * 今天 {@code STAGE_SPEC_REVIEW} 就是这样漏的：{@code stageKey} 返回 {@code spec_review}，
 * yml 里写的是 {@code spec-review}，谁也看不见。
 *
 * <p>两条硬要求：
 * <ol>
 *   <li>日志里必须同时出现<b>原始阶段名</b>、<b>查的那个键</b>、<b>回退到的值</b>——
 *       缺一个就只说明「有事发生」，说明不了「哪一边写错了」；</li>
 *   <li>同一个键只报<b>一次</b>。{@code maxRetriesFor} 在每次解析前都会被调，
 *       不限流的 WARN 等于把日志刷成噪音，那时没人会看。</li>
 * </ol>
 */
class AiParseConfigRetryWarnTest {

    private Logger configLogger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        configLogger = (Logger) LoggerFactory.getLogger(AiParseConfig.class);
        appender = new ListAppender<>();
        appender.start();
        configLogger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        configLogger.detachAppender(appender);
        appender.stop();
    }

    private static AiParseConfig config(StandardEnvironment env) {
        AiParseConfig cfg = new AiParseConfig(env);
        cfg.setDefaultMaxRetries(3);
        return cfg;
    }

    private List<String> warns() {
        return appender.list.stream()
                .filter(e -> e.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .collect(Collectors.toList());
    }

    /** 键不存在：必须报一条 WARN，且三样东西都在。 */
    @Test
    @DisplayName("配置里没有这个阶段的键 → WARN 要写清阶段名、键名与回退值")
    void missingKeyWarnsWithStageKeyAndFallback() {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                "test", java.util.Map.of("app.ai.parse.max-retries.review", "5")));
        AiParseConfig cfg = config(env);

        int retries = cfg.maxRetriesFor("spec_review");

        assertEquals(3, retries, "取不到键就按默认值回退，这是既有行为");
        List<String> warnings = warns();
        assertEquals(1, warnings.size(), "回退必须留一条 WARN，实际条数：" + warnings.size());
        String w = warnings.get(0);
        assertTrue(w.contains("spec_review"), "必须写出原始阶段名（用户可能把 stageKey 拼错了）：" + w);
        assertTrue(w.contains("app.ai.parse.max-retries.spec_review"),
                "必须写出实际查的键，否则不知道该去 yml 里改哪一行：" + w);
        assertTrue(w.contains("3"), "必须写出回退到的值，否则看不出「我配的 5 没生效」：" + w);
    }

    /** 键存在且合法：一条 WARN 都不许有，否则正常的阶段会被噪音淹没。 */
    @Test
    @DisplayName("键存在且合法 → 不许报 WARN")
    void configuredKeyDoesNotWarn() {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                "test", java.util.Map.of("app.ai.parse.max-retries.spec-review", "5")));
        AiParseConfig cfg = config(env);

        assertEquals(5, cfg.maxRetriesFor("spec-review"));
        assertTrue(warns().isEmpty(), "配好了还报 WARN，等于让警告失去意义：" + warns());
    }

    /** 同一个键只报一次：这个方法每个阶段每次解析都会调，重复报会刷屏。 */
    @Test
    @DisplayName("同一个缺失的键只报第一次，重复调用不再刷日志")
    void sameMissingKeyWarnsOnlyOnce() {
        AiParseConfig cfg = config(new StandardEnvironment());

        cfg.maxRetriesFor("nobody-configured-this");
        cfg.maxRetriesFor("nobody-configured-this");
        cfg.maxRetriesFor("nobody-configured-this");

        assertEquals(1, warns().size(),
                "同一条回退报了 " + warns().size() + " 次 —— 一条会被刷屏的 WARN 等于没有");
    }

    /** 不同的键各自报一次：去重不能把「另一个阶段也配错了」一起吞掉。 */
    @Test
    @DisplayName("不同的缺失键各报一次，去重不能互相吞掉")
    void differentMissingKeysEachWarnOnce() {
        AiParseConfig cfg = config(new StandardEnvironment());

        cfg.maxRetriesFor("stage-a");
        cfg.maxRetriesFor("stage-b");
        cfg.maxRetriesFor("stage-a");

        List<String> warnings = warns();
        assertEquals(2, warnings.size(), "两个不同的键应各报一次，实际：" + warnings);
        assertTrue(warnings.stream().anyMatch(w -> w.contains("stage-a")));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("stage-b")));
    }

    /** 非法值（不是数字）也要留痕：它和「没配」是两种不同的手误，但都不能静默。 */
    @Test
    @DisplayName("键存在但值非法 → 也要 WARN，并说明是解析失败而不是没配")
    void invalidValueWarnsToo() {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                "test", java.util.Map.of("app.ai.parse.max-retries.unit-test", "three")));
        AiParseConfig cfg = config(env);

        int retries = cfg.maxRetriesFor("unit-test");

        assertEquals(3, retries, "非法值回退默认值");
        List<String> warnings = warns();
        assertFalse(warnings.isEmpty(), "配了 'three' 却静默回退 —— 用户会以为 3 是他自己配的");
        assertTrue(warnings.get(0).contains("three"),
                "必须把非法原值打出来，否则不知道该改什么：" + warnings.get(0));
    }
}
