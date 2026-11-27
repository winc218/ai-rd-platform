package com.bank.aird.config;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * 用量与质量看板（{@code /insights}）配置。
 *
 * <p><b>范式</b>：照 {@link ClaimConfig} 写成 {@code @Configuration @Data} + 每字段
 * {@code @Value("${key:default}")} <b>同时写死 Java 默认值</b>。这样 {@code application.yml}
 * 一个字都不改也能跑；运维要覆盖时再配。字段默认值与注解里的默认值必须保持相等，
 * 否则「yml 里没写」和「yml 里写了等于默认值」会出现两种行为。</p>
 *
 * <p><b>本看板只读</b>：这里没有任何"开关后台任务"的键。PRD §6.2 已明确不设
 * {@code patrol.enabled} / {@code patrol.interval-hours}——本轮没有定时任务，没有消费者就不预留配置。</p>
 *
 * <p><b>{@link #assertConsistency()} 为什么必须让启动失败</b>：阈值配错不会让任何请求报错，
 * 它只会让巡检<b>长期误报或长期漏报</b>。这类缺陷比启动失败难发现得多——没人会因为它去查配置。
 * 所以两个跨配置的耦合关系在这里做硬断言，宁可起不来。</p>
 */
@Configuration
@Data
public class InsightsConfig {

    /** 页面总开关。默认 true：纯只读、无后台行为，开不会带来风险；关掉只用于演示环境屏蔽。 */
    @Value("${app.insights.enabled:true}")
    private boolean enabled = true;

    /*
     * 【已删除】app.insights.window-default-days
     *
     * 它曾经是"半死键"：代码确实读了它（InsightsController 的 windowDays==null 分支），
     * 所以"没有任何代码读它"的说法是错的；但那个分支**永远走不到**——前端是
     * 「近 7 / 30 / 90 天」三个固定按钮，必然显式传 windowDays。
     * 于是"改了没反应"，比没有这个键更糟：运维会以为调了它就能改默认窗口。
     *
     * 判据不能停在"grep 得到读取点"，要再问一句"这个读取点会不会被执行"。
     * 现在默认值写在 InsightsController.DEFAULT_WINDOW_DAYS（常量 30），不读配置。
     */
    /**
     * P1 阈值（天）。<b>必须 ≥ {@code app.claim.remind-days}</b>，否则会出现"催办已经发了，巡检却说没超时"。
     *
     * <p>为什么不能写死：{@code ClaimConfig.remindDays} 是运维在 {@code app.claim.remind-days} 里调的
     * （{@code ClaimConfig.java:32-34}，默认 2）。两处各写一份常量，改一处就漂移——所以本键保留为配置，
     * 并在 {@link #assertConsistency()} 里做<b>跨配置类的自动化断言</b>（读 ClaimConfig 实际生效值，不读默认值）。
     * 默认值 2 与 ClaimConfig 默认值 2 相等，满足"≥"。</p>
     */
    @Value("${app.insights.patrol.claim-timeout-days:2}")
    private int claimTimeoutDays = 2;

    /** P3 阈值（天）。 */
    @Value("${app.insights.patrol.block-stall-days:3}")
    private int blockStallDays = 3;

    /** P4 / M10 阈值（天）。 */
    @Value("${app.insights.patrol.stall-days:3}")
    private int stallDays = 3;

    /** P5 阈值（天）。 */
    @Value("${app.insights.patrol.escalation-days:1}")
    private int escalationDays = 1;

    /** P6 阈值（分钟）。<b>必须 &gt; {@code app.generation.stale-minutes}</b>，启动期断言见 {@link #assertConsistency()}。 */
    @Value("${app.insights.patrol.running-timeout-minutes:30}")
    private int runningTimeoutMinutes = 30;

    /** M5 的回溯天数：为了给窗口内第一条流转找到"上一跳"的落点。 */
    @Value("${app.insights.dwell-lookback-days:90}")
    private int dwellLookbackDays = 90;

    /** M10/P4 的"进入时刻可查范围"（天）。超出的按"≥N 天"处理并标 approximate。 */
    @Value("${app.insights.stall-lookback-days:90}")
    private int stallLookbackDays = 90;

    /** P6 阈值与启动回收阈值的耦合断言：小于等于就等于把"正常任务"报成异常。 */
    @Value("${app.generation.stale-minutes:10}")
    private long generationStaleMinutes = 10L;

    /** 直接注入既有配置类，断言读的是<b>实际生效值</b>而不是另一个硬编码默认值。 */
    private final ClaimConfig claimConfig;

    /**
     * @param claimConfig 既有认领配置（P1 阈值要对齐它的 {@code remindDays}）
     */
    public InsightsConfig(ClaimConfig claimConfig) {
        this.claimConfig = claimConfig;
    }

    /**
     * 启动期跨配置一致性断言。任一条不成立即抛 {@link IllegalStateException} → 容器启动失败。
     *
     * <p>两条断言的方向都是从「宁可起不来」出发的：</p>
     * <ol>
     *   <li>P6 阈值 ≤ 启动回收阈值：{@code GenerationTaskRecovery}（{@code GenerationTaskRecovery.java:45-56}）
     *       只在<b>启动时</b>回收 RUNNING 超时任务。若巡检阈值也设成 10 分钟，重启瞬间的正常任务
     *       会被报成异常，而且下一次重启前一直挂着。</li>
     *   <li>P1 阈值 &lt; 催办阈值：会出现"催办已经发出、巡检却说没超时"——两个功能对同一件事给出相反结论，
     *       用户无法判断该信哪个。</li>
     * </ol>
     */
    @PostConstruct
    void assertConsistency() {
        if (runningTimeoutMinutes <= generationStaleMinutes) {
            throw new IllegalStateException(
                    "app.insights.patrol.running-timeout-minutes(" + runningTimeoutMinutes
                            + ") 必须大于 app.generation.stale-minutes(" + generationStaleMinutes
                            + ")：否则巡检会把启动回收前的正常任务报成异常（PRD §5.1 P6 说明）");
        }
        // P1 与催办阈值的耦合：巡检阈值小于催办阈值 = "催办已发但巡检说没超时"，两套口径打架。
        // 读 claimConfig.getRemindDays()（实际生效值），不是再写一个 2。
        if (claimTimeoutDays < claimConfig.getRemindDays()) {
            throw new IllegalStateException(
                    "app.insights.patrol.claim-timeout-days(" + claimTimeoutDays
                            + ") 必须 ≥ app.claim.remind-days(" + claimConfig.getRemindDays()
                            + ")：否则巡检判定「未超时」而催办已经发出，两个功能对同一件事给出相反结论");
        }
    }
}
