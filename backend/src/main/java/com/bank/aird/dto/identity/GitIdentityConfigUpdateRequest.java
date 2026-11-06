package com.bank.aird.dto.identity;

import java.util.List;

/**
 * Git 身份配置更新请求（对齐 07 §21.1 接口 48 / PRD §4L.3 V2/V3）。
 *
 * <p>字段可空：为 {@code null} 表示不修改。</p>
 */
public record GitIdentityConfigUpdateRequest(
        List<String> allowedDomains,
        List<String> blockedDomains) {
}
