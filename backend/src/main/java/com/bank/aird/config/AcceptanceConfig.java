package com.bank.aird.config;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * 交付前验收核验（AC 验收依据 + ⑧ 前置门禁）配置。
 *
 * <p><b>范式</b>：照 {@code InsightsConfig} / {@code ClaimConfig} 写成 {@code @Configuration @Data}
 * + 每字段 {@code @Value("${key:default}")} <b>同时写死 Java 默认值</b>，
 * 这样 {@code application.yml} 一个字都不改也能跑，字段默认值与注解默认值必须相等。</p>
 */
@Configuration
@Data
public class AcceptanceConfig {

    /**
     * 整套验收核验闸门的<b>唯一</b>开关，横跨三处：① 验收是否强制表态；② ⑧ 是否阻断；
     * ③ ⑧ 留痕写 {@code GATE_OFF} / {@code GATE_PASS}。
     *
     * <p><b>默认 false 的两层实证</b>（设计 §5.4）：① {@code DataInitializer} 全文无一次
     * {@code setAcceptedBy}，种子库 0 条 AC 被验收过；② 种子库只有 4 处 {@code assign(...)}，
     * r8/r9/r10 的故事全在 Backlog，而那些故事在界面上根本没有验收入口（入口只在迭代详情）。
     * 默认开 = 新装演示环境第一天就撞墙。</p>
     *
     * <p><b>为什么只有一个键</b>（PRD §6）：两个键会产生"要求依据但不阻断"（成本全付、收益全无）
     * 与"阻断但不要求依据"（只读做不了，等于永久阻断）。关掉它，验收也<b>不再</b>要求依据。</p>
     *
     * <p><b>"关闭 = 与升级前逐字一致"</b>（lead 裁决 B）：关闭时 ⑧ 不读 AC、不数 AC，
     * {@code /detail} 响应一字不改，{@code /acceptance-summary} 返回 404。
     * 这是银行部署场景下比"证明判定没死"更硬的性质。</p>
     */
    @Value("${app.acceptance.gate.enabled:false}")
    private boolean gateEnabled = false;

    /**
     * 依据选择器一次最多返回多少条候选事实（<b>纯展示上限，不影响判定</b>）。
     *
     * <p>它不是产品阈值，所以没有"设成多少圈"的语义，只有"不能为 0"这一条硬约束——
     * 为 0 时选择器永远空列表，而接口不会报错，症状是"依据挂不上、也没有任何提示"。
     * 因此把这条约束做成启动期断言（见 {@link #assertConsistency()}）。</p>
     */
    @Value("${app.acceptance.basis-picker-limit:200}")
    private int basisPickerLimit = 200;

    /**
     * 启动期一致性断言：任一条不成立即抛 {@link IllegalStateException} → <b>容器启动失败</b>。
     *
     * <p>为什么必须让启动失败：{@code basis-picker-limit=0} 不会让任何请求报错，
     * 它只会让运维看到"选择器永远是空的"，然后在业务侧排查半天。宁可起不来。</p>
     */
    @PostConstruct
    void assertConsistency() {
        if (basisPickerLimit < 1) {
            throw new IllegalStateException(
                    "app.acceptance.basis-picker-limit(" + basisPickerLimit
                            + ") 必须 ≥ 1：该键是依据选择器的候选条数上限，为 0 时选择器恒为空"
                            + "且不会报任何错（症状是「依据挂不上、也没有提示」）");
        }
    }
}
