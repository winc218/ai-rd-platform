package com.bank.aird.config;

import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * 发布恢复任务配置（对齐 docs/design/管线产物落仓打通方案.md §3.5、§4.1）。
 *
 * <p><b>为什么恢复任务要有自己的开关与阈值</b>：它会在后台<b>改状态</b>——把「提交中（结果未知）」
 * 认领成「已提交」。这比只读轮询危险得多，所以必须能在不改代码的前提下关掉，
 * 也必须能调「多久算超时」。测试里默认关闭（见 {@code application-test.yml}），
 * 因为定时任务在测试上下文中会真的跑，而单测需要自己控制「什么时候扫一次」。</p>
 *
 * <p>键前缀 {@code app.codegen.publish-recovery.*}，与 {@link ClaimConfig} 的
 * {@code app.claim.*} 平行，互不覆盖。</p>
 */
@Configuration
@Data
public class PublishRecoveryConfig {

    /**
     * 是否启用定时恢复。默认 true。
     *
     * <p>关掉只影响 {@code @Scheduled} 那一层；手动触发的「核对提交」按钮不受影响——
     * 用户永远应当能主动核对一次。</p>
     */
    @Value("${app.codegen.publish-recovery.enabled:true}")
    private boolean enabled = true;

    /** 定时扫描的起点延迟（毫秒）。给应用启动留出 Flyway 与预热时间，避免一启动就抢行。 */
    @Value("${app.codegen.publish-recovery.initial-delay-ms:120000}")
    private long initialDelayMs = 120_000L;

    /** 扫描间隔（分钟）。 */
    @Value("${app.codegen.publish-recovery.interval-minutes:2}")
    private int intervalMinutes = 2;

    /**
     * 一次提交「多久没动静才算超时」（秒）。
     *
     * <p>必须显著大于一次提交的正常耗时：抢得太早会把<b>正被正常请求端着</b>的行夺过来回查，
     * 于是同一份发布被两条链路同时处理。宁可晚一点，也不要抢正在飞的那一次。</p>
     */
    @Value("${app.codegen.publish-recovery.stale-seconds:600}")
    private long staleSeconds = 600L;

    /** 建 MR 阶段「多久没动静才算超时」（秒）。 */
    @Value("${app.codegen.publish-recovery.mr-stale-seconds:600}")
    private long mrStaleSeconds = 600L;

    /** 供 {@code fixedDelayString} 的 SpEL 调用：{@code #{@publishRecoveryConfig.intervalMs()}}。 */
    public long intervalMs() {
        return Math.max(1, intervalMinutes) * 60_000L;
    }
}
