package com.bank.aird.dto.system;

import java.math.BigDecimal;

/**
 * AI 模型配置对外视图（v1.2 P0：<b>密钥不回显</b>）。
 *
 * <p><b>为什么要有这个 VO</b>：v1.1 的 {@code GET/POST /api/v1/model-configs} 直接返回
 * {@link com.bank.aird.entity.ModelConfig} 实体，把 {@code apiKeyEnc} 原样吐给前端；而该字段当时是
 * 裸 Base64（可逆），等于把 API Key 明文交给浏览器与访问日志。本 VO 只暴露两项密钥状态：</p>
 * <ul>
 *   <li>{@code apiKeyConfigured}：是否已配置密钥（前端据此显示「已配置 / 未配置」）；</li>
 *   <li>{@code apiKeyMasked}：尾 4 位掩码（形如 {@code ****ab12}），仅供管理员核对是哪把密钥。</li>
 * </ul>
 *
 * <p><b>约束</b>：本类不得出现任何密文/明文密钥字段；前端也不需要——编辑时留空即表示不修改。</p>
 *
 * @param apiKeyConfigured 是否已配置 API Key（密钥本体永不返回）
 * @param apiKeyMasked     尾 4 位掩码，如 {@code ****ab12}；未配置时为 {@code null}
 */
public record ModelConfigVO(
        Long id,
        String name,
        String baseUrl,
        String model,
        BigDecimal temperature,
        Boolean supportsJsonSchema,
        Integer timeout,
        Integer maxRetries,
        Boolean defaultFlag,
        Boolean active,
        boolean apiKeyConfigured,
        String apiKeyMasked) {
}
