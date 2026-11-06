package com.bank.aird.dto.credential;

import java.time.Instant;

/**
 * 个人 Git 凭据绑定请求（对齐 07 §21.6 接口 66 / PRD §4L.5 C1）。
 *
 * <p>{@code secret} 为明文 PAT/OAuth token，<b>HTTPS 提交后立即加密</b>，前端与日志均不落明文。</p>
 *
 * @param repoId         按仓库绑定（可空 = 默认凭据）
 * @param credentialType 凭据类型（PAT / OAUTH，默认 PAT）
 * @param secret         明文凭据（必填）
 * @param scope          最小权限 scope（可空 → 默认 read_repository,write_repository）
 * @param expiresAt      过期时间（PAT 有则填，可空）
 */
public record GitCredentialBindRequest(
        Long repoId,
        String credentialType,
        String secret,
        String scope,
        Instant expiresAt) {
}
