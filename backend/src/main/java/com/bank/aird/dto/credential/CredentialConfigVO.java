package com.bank.aird.dto.credential;

/**
 * 凭据加密 / 三路径开关配置视图（对齐 07 §21.6 接口 69）。
 *
 * <p><b>敏感项脱敏</b>：{@code aesKeyRef} 是环境变量<b>名</b>（可回显），<b>不含</b>密钥明文——
 * 平台从不回显密钥，也不落库。</p>
 */
public record CredentialConfigVO(
        String aesKeyRef,
        Boolean allowServiceAccountImpersonation,
        String identityPath) {
}
