package com.bank.aird.dto.identity;

import java.util.List;

/**
 * 更新 Git 邮箱后缀白名单（{@code PUT /api/v1/system/identity-config}）。
 *
 * <p><b>只改白名单，不改开关</b>：开关 {@code app.git-identity.enforce-domain} 属部署配置，
 * 本接口有意不落库它——收下来又存不住，就是「看起来改了、重启回默认」那类事故。</p>
 *
 * <p><b>为什么还要显式接住 {@code enforceDomain} 字段（而不是让 Jackson 当未知字段忽略）</b>：
 * 若直接忽略，调用方发 {@code {"allowedDomains":[...],"enforceDomain":true}} 会拿到 <b>200</b>，
 * 响应里 {@code enforceDomain} 仍是 false——请求「成功」了但想改的那件事没发生，而这正是本仓
 * 反复出现的坑。接住它并<b>明确 400</b>，把「改哪、怎么改」直接告诉调用方，比静默成功诚实。
 * 只有显式传这个字段才会被拒（不传 = null，正常保存）。</p>
 *
 * <p>条目允许写成 {@code @abc-bank.com}（前导 {@code @} 会被去掉）与任意大小写；
 * 空数组是<b>合法</b>的（表示「开启时不允许任何域」，启动会 warn），但含空串/空格/非法字符
 * 会整单 400，并在消息里指出第几项。</p>
 *
 * @param allowedDomains 后缀列表（如 {@code ["abc-bank.com", "mail.abc-bank.com"]}）
 * @param enforceDomain  开关值；<b>只用于识别「试图通过接口改开关」并回 400</b>，不会被保存
 */
public record IdentityConfigUpdateRequest(List<String> allowedDomains, Boolean enforceDomain) {

    /** 兼容只传白名单的调用方（服务端/测试构造请求时不必写 null）。 */
    public IdentityConfigUpdateRequest(List<String> allowedDomains) {
        this(allowedDomains, null);
    }
}
