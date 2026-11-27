package com.bank.aird.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link InsightsConfig} 的启动期跨配置断言（T01 判据 8、9）。
 *
 * <p><b>为什么不用 {@code @SpringBootTest} 起整个应用</b>：这条判据要验的是
 * 「阈值配错 → 容器起不来」。起整个应用要跑 Flyway、DataInitializer、Security 链，
 * 一个断言要几十秒，且失败原因会被几十层 Bean 创建日志淹没——真正的原因（那一句中文断言）
 * 反而看不到。这里只装配两个配置类，{@code refresh()} 抛的就是那条断言本身。</p>
 *
 * <p><b>为什么是 {@code refresh()} 抛异常而不是"手工调 assertConsistency"</b>：
 * 手工调用只能证明"这个方法会抛"，证明不了"它被容器调用了"。判据 8/9 的原文是
 * <b>启动失败</b>，所以必须让 {@code @PostConstruct} 真的在 refresh 过程中执行。</p>
 *
 * <p><b>与 T02 的关系</b>：这两个键（P6 阈值、P1 阈值）在 T04 会被巡检服务读取，
 * 但"配错就起不来"这条保护在 T01 就要生效——否则 T04 写完之后才第一次发现配错，
 * 前面所有联调都是在错误阈值上做的。</p>
 */
class InsightsConfigStartupTest {

    /**
     * 装配 {@link InsightsConfig} + {@link ClaimConfig} 并 refresh。
     *
     * @param properties 形如 {@code key=value} 的覆盖项
     * @return 已刷新的上下文（调用方负责关闭）
     */
    private AnnotationConfigApplicationContext refreshWith(String... properties) {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        if (properties.length > 0) {
            TestPropertyValues.of(properties).applyTo(ctx);
        }
        // @Value 占位符解析需要它；显式注册是为了不依赖 Spring 内部是否自动装配
        ctx.register(PropertySourcesPlaceholderConfigurer.class);
        ctx.register(ClaimConfig.class, InsightsConfig.class);
        ctx.refresh();
        return ctx;
    }

    /** 收集异常链上所有 message（BeanCreationException 会把真实原因包在 cause 里）。 */
    private String allMessages(Throwable ex) {
        List<String> messages = new ArrayList<>();
        Throwable current = ex;
        while (current != null) {
            if (current.getMessage() != null) {
                messages.add(current.getMessage());
            }
            current = current.getCause();
        }
        return String.join(" || ", messages);
    }

    @Test
    @DisplayName("配置键清单是封闭集合：加键必须先想清楚「谁读它、那条分支走不走得到」")
    void configKeySetIsClosed() throws IllegalAccessException {
        Set<String> keys = new TreeSet<>();
        for (Field field : InsightsConfig.class.getDeclaredFields()) {
            Value value = field.getAnnotation(Value.class);
            if (value == null) {
                continue;
            }
            // "${app.insights.patrol.stall-days:3}" → app.insights.patrol.stall-days
            String expression = value.value();
            String withoutWrapper = expression.substring(2, expression.length() - 1);
            int colon = withoutWrapper.indexOf(':');
            keys.add(colon < 0 ? withoutWrapper : withoutWrapper.substring(0, colon));
        }

        Set<String> expected = new TreeSet<>(List.of(
                "app.insights.enabled",
                "app.insights.patrol.claim-timeout-days",
                "app.insights.patrol.block-stall-days",
                "app.insights.patrol.stall-days",
                "app.insights.patrol.escalation-days",
                "app.insights.patrol.running-timeout-minutes",
                "app.insights.dwell-lookback-days",
                "app.insights.stall-lookback-days",
                "app.generation.stale-minutes"));

        assertEquals(expected, keys,
                "配置键集合变了。加键之前先回答两个问题：① 生产代码哪一行读它（getter 调用点）；"
                        + "② 那个读取点会不会被执行（分支可达吗）。"
                        + "app.insights.window-default-days 就是被第②条淘汰的：它确实有一个读取点，"
                        + "但那条分支要求 windowDays==null，而前端是三个固定按钮必然显式传值 → 读了永不生效。"
                        + "删掉它正是这条断言的来历。");

        assertFalse(keys.contains("app.insights.window-default-days"),
                "这个键已按裁决删除（半死键）：前端必然显式传 windowDays，缺省分支不可达。"
                        + "若确要恢复，必须同时让前端从接口取默认值，否则运维改了配置不会有任何反应。");
    }

    @Test
    @DisplayName("默认值下正常启动：enabled=true、P1=2、P6=30、dwell/stall 回溯 90、stale-minutes 10")
    void startsWithDefaults() {
        try (AnnotationConfigApplicationContext ctx = refreshWith()) {
            InsightsConfig config = ctx.getBean(InsightsConfig.class);
            assertTrue(config.isEnabled(), "默认必须开启：纯只读接口，开着不会带来风险");
            assertEquals(2, config.getClaimTimeoutDays());
            assertEquals(30, config.getRunningTimeoutMinutes());
            assertEquals(90, config.getDwellLookbackDays());
            assertEquals(90, config.getStallLookbackDays());
            assertEquals(10L, config.getGenerationStaleMinutes());
        }
    }

    @Test
    @DisplayName("判据8：running-timeout-minutes=5（≤ stale-minutes 10）→ 启动失败，文案含两个数值")
    void failsWhenRunningTimeoutNotGreaterThanStaleMinutes() {
        Exception ex = assertThrows(Exception.class,
                () -> refreshWith("app.insights.patrol.running-timeout-minutes=5"),
                "P6 阈值 ≤ 启动回收阈值时必须让容器起不来，否则重启瞬间的正常任务会被长期报成异常");
        String message = allMessages(ex);
        assertTrue(message.contains("app.insights.patrol.running-timeout-minutes(5)"),
                "文案必须写明配错的键与实际值，运维才知道改哪；实际：" + message);
        assertTrue(message.contains("app.generation.stale-minutes(10)"),
                "文案必须写明对齐目标与它当前生效值；实际：" + message);
    }

    @Test
    @DisplayName("判据9：claim-timeout-days=1（< remind-days 2）→ 启动失败，文案含「必须 ≥ app.claim.remind-days(2)」")
    void failsWhenClaimTimeoutBelowRemindDays() {
        Exception ex = assertThrows(Exception.class,
                () -> refreshWith("app.insights.patrol.claim-timeout-days=1"),
                "巡检阈值小于催办阈值时必须让容器起不来：否则催办已发、巡检却说没超时");
        String message = allMessages(ex);
        assertTrue(message.contains("app.insights.patrol.claim-timeout-days(1)"),
                "文案必须写明配错的键与实际值；实际：" + message);
        assertTrue(message.contains("必须 ≥ app.claim.remind-days(2)"),
                "文案必须给出对齐目标与对方实际生效值（读的是 ClaimConfig，不是又写一个 2）；实际：" + message);
    }

    @Test
    @DisplayName("两个阈值恰好相等时 P6 仍然失败（判据是「必须大于」，不是「大于等于」）")
    void failsWhenRunningTimeoutEqualsStaleMinutes() {
        Exception ex = assertThrows(Exception.class,
                () -> refreshWith("app.insights.patrol.running-timeout-minutes=10"),
                "等于也属于「正常任务会被报异常」：边界必须严格大于");
        assertTrue(allMessages(ex).contains("必须大于"));
    }

    @Test
    @DisplayName("P1 阈值调大到与催办阈值相等时通过（判据是「≥」）")
    void passesWhenClaimTimeoutEqualsRemindDays() {
        try (AnnotationConfigApplicationContext ctx =
                     refreshWith("app.insights.patrol.claim-timeout-days=2")) {
            assertEquals(2, ctx.getBean(InsightsConfig.class).getClaimTimeoutDays());
        }
    }

    @Test
    @DisplayName("改 app.claim.remind-days 会连带改变断言（证明读的是实际生效值，不是硬编码 2）")
    void crossCheckReadsActualClaimConfigValue() {
        Exception ex = assertThrows(Exception.class,
                () -> refreshWith("app.claim.remind-days=5"),
                "remind-days 调到 5 之后，默认 claim-timeout-days=2 就不满足了，必须起不来");
        assertTrue(allMessages(ex).contains("app.claim.remind-days(5)"),
                "断言读到的必须是注入后的 5，而不是默认值 2；实际：" + allMessages(ex));
    }
}
