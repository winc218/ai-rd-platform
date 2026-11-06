package com.bank.aird.dto.credential;

import com.bank.aird.entity.UserGitCredential;
import com.bank.aird.service.identity.CredentialCryptoService;

import java.time.Instant;

/**
 * 个人 Git 凭据脱敏视图（对齐 07 §21.6 接口 65 / PRD §4L.5 C3）。
 *
 * <p><b>仅展示脱敏字段</b>：类型 / 权限范围 / 有效期 / 状态 / 最近校验时间 / 指纹（{@code ****xxxx}）；
 * <b>任何接口不返回凭据明文</b>。</p>
 */
public record GitCredentialVO(
        Long id,
        Long userId,
        Long repoId,
        String credentialType,
        String fingerprintMasked,
        String scope,
        Instant expiresAt,
        String status,
        Instant lastVerifiedAt,
        Instant boundAt,
        Instant revokedAt) {

    public static GitCredentialVO of(UserGitCredential c, CredentialCryptoService crypto) {
        return new GitCredentialVO(c.getId(), c.getUserId(), c.getRepoId(),
                c.getCredentialType() == null ? null : c.getCredentialType().name(),
                crypto.maskedFingerprint(c.getSecretFingerprint()), c.getScope(), c.getExpiresAt(),
                c.getStatus() == null ? null : c.getStatus().name(), c.getLastVerifiedAt(),
                c.getBoundAt(), c.getRevokedAt());
    }
}
