package com.bank.aird.dto.identity;

/**
 * 用户 Git 身份更新请求（对齐 07 §21.1 接口 46 / PRD §4L.3）。
 *
 * <p>写入时实时域校验：非法域 400；修改留痕（AuditLog：操作人+时间+前后值）。</p>
 */
public record GitIdentityUpdateRequest(
        String gitName,
        String gitEmail,
        String gitAccountRef) {
}
