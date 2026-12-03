package com.bank.aird.support;

/**
 * 「本类测的是<b>平台代推送</b>（路径A）」的显式声明。
 *
 * <h3>为什么需要它</h3>
 * <p>2026-12-03 起 {@code app.codegen.platform-push-enabled} <b>默认 false</b>——平台只生成代码与补丁包，
 * 不建分支、不提交、不建 MR。而仓里有一批用例验证的正是「平台怎么建分支、怎么提交、失败怎么留痕、
 * outbox 怎么落」这些能力。<b>这些能力没有消失</b>，只是不再默认开启。</p>
 *
 * <p>所以由用例自己声明「我在测路径A」，把开关显式打开——而不是把默认值改回去。
 * 后者会让「默认不推送」这条新产品行为<b>永远没有回归</b>，而它恰恰是风险最大的那条：
 * 一旦有人误把短路点挪到落库之前，默认路径导出的补丁包会静默变成空包。</p>
 *
 * <h3>用法与边界</h3>
 * <pre>{@code
 * @TestPropertySource(properties = PlatformPush.ENABLED)
 * @SpringBootTest
 * class SomeTest { ... }
 * }</pre>
 *
 * <p>⚠️ <b>不要拿它「让测试变绿」</b>。只有当类里断言的确实是「平台建分支 / 提交 / MR / outbox / 认领」
 * 时才加。测「只生成、不推送」的用例应当<b>不加</b>；两种形态各有一批用例，才是完整的行为覆盖。</p>
 */
public final class PlatformPush {

    /** 打开路径A 的属性串（`@TestPropertySource` 直接引用，避免 12 处各写一遍字符串）。 */
    public static final String ENABLED = "app.codegen.platform-push-enabled=true";

    private PlatformPush() {
    }
}
