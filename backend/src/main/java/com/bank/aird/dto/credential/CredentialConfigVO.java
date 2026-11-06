package com.bank.aird.dto.credential;

/**
 * 凭据加密 / KMS / 三路径开关配置视图（对齐 07 §21.6 接口 69）。
 *
 * <p><b>敏感项脱敏</b>：{@code aesKeyRef} 为环境变量名（可回显）；{@code kmsKeyId} 为密钥 ID（可回显）；
 * 均<b>不含</b>密钥明文。</p>
 */
public record CredentialConfigVO(
        String encryptionMode,
        String aesKeyRef,
        String kmsKeyId,
        Boolean allowServiceAccountImpersonation,
        String identityPath) {
}
