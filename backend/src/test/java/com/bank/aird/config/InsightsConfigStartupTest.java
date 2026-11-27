package com.bank.aird.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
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

    /**
     * 配置键清单是<b>封闭集合</b>：加键必须先想清楚「谁读它、那条分支走不走得到」。
     *
     * <p><b>它守什么</b>：反射取 {@link InsightsConfig} 上所有 {@code @Value} 字段的键名，
     * 断言集合恰好等于这 9 个。加键会立刻红，逼作者回答两个问题：
     * ① 生产代码哪一行读它（getter 调用点）；② 那个读取点会不会被执行（分支可达吗）。</p>
     *
     * <p><b>它守不住什么（四条，全部静默通过）</b>：</p>
     * <ol>
     *   <li><b>嵌套 {@code @Value} 的内层键</b>：{@code "${app.a:${app.b:1}}"} 只会被认出
     *       {@code app.a}，内层 {@code app.b} 完全不可见。解析见 {@link #keyOf(String)}，
     *       行为由 {@link #keyParsingIsPinnedForNestedDefaults()} 钉住；</li>
     *   <li><b>{@code @ConfigurationProperties(prefix="app.insights")} 类</b>：本闸门只反射
     *       {@code @Value} 注解，前缀绑定写法加的字段一个字都看不见；</li>
     *   <li><b>只扫 {@link InsightsConfig} 一个类</b>：将来新增第二个 {@code @Value} 配置类
     *       （例如把巡检阈值拆成 {@code InsightsPatrolConfig}）时，<b>本闸门不会自动覆盖它</b>，
     *       必须同时把它加进来（按裁决本轮不做扫包：扫包要处理"有些类的 {@code @Value}
     *       是给别的功能用的"，代价大于收益）；</li>
     *   <li><b>继承字段</b>：用的是 {@code getDeclaredFields()}，不含父类字段。当前
     *       {@link InsightsConfig} 无父类，由 {@link #configKeySetIsClosed()} 里那条
     *       {@code getSuperclass()} 断言钉住；真要继承必须先把闸门改成遍历 superclass 链。</li>
     * </ol>
     *
     * <p><b>为什么把边界写得这么细</b>：一条护栏如果没写清守不住什么，下一个人会以为它守住了全部。
     * 本轮已经栽过同类的坑——{@code InsightsSqlPortabilityTest} 用字符串匹配判断"有没有写时间函数"，
     * 它能证明"代码里没出现那个名字"，证明不了"运行时不会生成方言相关的 SQL"。</p>
     */
    @Test
    @DisplayName("配置键清单是封闭集合：加键必须先想清楚「谁读它、那条分支走不走得到」")
    void configKeySetIsClosed() throws IllegalAccessException {
        Set<String> expressions = new TreeSet<>();
        for (Field field : InsightsConfig.class.getDeclaredFields()) {
            Value value = field.getAnnotation(Value.class);
            if (value != null) {
                expressions.add(value.value());
            }
        }
        Set<String> keys = keysOf(expressions);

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

        assertEquals(Object.class, InsightsConfig.class.getSuperclass(),
                "本闸门用 getDeclaredFields()，不含父类字段。给 InsightsConfig 加父类会让父类的 @Value 全部漏检；"
                        + "真的要继承，必须同时把闸门改成遍历 superclass 链。");
    }

    /**
     * {@code @Value} 表达式 → 键名：取外层 {@code ${}} 内、第一个 {@code ':'} 之前的部分。
     *
     * <p><b>这是测试侧对 Spring 行为的<b>假设</b>，不是 Spring 本身。</b>
     * 若将来 Spring 改变解析方式（例如支持嵌套占位符求值），本方法不会跟着变，
     * 闸门给出的结论就会与真实行为脱节 —— 那时必须重写本方法，而不是改断言。</p>
     *
     * <p>同一个盲区已经出现过一次：{@code InsightsSqlPortabilityTest} 用字符串匹配
     * 判断"有没有写时间函数"，它能证明"代码里没出现那个名字"，证明不了"运行时不会生成方言相关的 SQL"。
     * <b>字符串层面的检查永远无法证明运行时的行为</b>，本方法只是把这个盲区缩到最小，不是消除。</p>
     *
     * <p><b>为什么不收 {@code Value} 注解而是收字符串</b>：{@code @Value} 的实例在测试里造不出来
     * （注解要么由代理生成、要么由 {@link Field} 持有），收字符串才能拿合成输入做正向控制。
     * 字段扫描那半仍然反射取 {@code value()} 再喂进来。</p>
     *
     * @param expression 形如 {@code ${app.x:3}} / {@code ${app.x}} / {@code ${app.url:http://a.b}}
     * @return 键名；输入不是 {@code ${...}} 形式时原样返回（让它去撞预期集合而不是被静默丢掉）
     */
    static String keyOf(String expression) {
        if (expression == null || expression.length() < 3
                || !expression.startsWith("${") || !expression.endsWith("}")) {
            return String.valueOf(expression);
        }
        String withoutWrapper = expression.substring(2, expression.length() - 1);
        int colon = withoutWrapper.indexOf(':');
        return colon < 0 ? withoutWrapper : withoutWrapper.substring(0, colon);
    }

    /**
     * 批量版 {@link #keyOf(String)}。
     *
     * @param expressions 表达式集合
     * @return 键名集合
     */
    static Set<String> keysOf(Collection<String> expressions) {
        Set<String> keys = new TreeSet<>();
        if (expressions == null) {
            return keys;
        }
        for (String expression : expressions) {
            keys.add(keyOf(expression));
        }
        return keys;
    }

    @Test
    @DisplayName("正向控制：嵌套默认值只认出外层键，「内层静默不可见」这条边界被钉住")
    void keyParsingIsPinnedForNestedDefaults() {
        assertEquals("app.x", keyOf("${app.x:3}"));
        assertEquals("app.x", keyOf("${app.x}"));
        assertEquals("app.url", keyOf("${app.url:http://a.b}"),
                "默认值里含冒号时按第一个 ':' 切，否则 app.url 会被切成 http");
        assertEquals("app.a", keyOf("${app.a:${app.b:1}}"),
                "嵌套：外层 app.a 认对，内层 app.b 静默不可见 —— 这是本闸门守不住的第一类边界");
        assertEquals(Set.of("app.a"), keysOf(List.of("${app.a:${app.b:1}}")),
                "整批解析时内层键同样不会出现；若哪天它出现了，说明有人改了 keyOf —— "
                        + "那时要么同步更新 configKeySetIsClosed 的边界表，要么说明 Spring 语义变了");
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
