package com.bank.aird.dto.credential;

/**
 * 凭据加密 / KMS / 三路径开关配置更新请求（对齐 07 §21.6 接口 69）。
 *
 * <p>字段可空：为 {@code null} 表示不修改。</p>
 */
public record CredentialConfigUpdateRequest(
        String encryptionMode,
        String aesKeyRef,
        String kmsKeyId,
        Boolean allowServiceAccountImpersonation,
        String identityPath) {
}
