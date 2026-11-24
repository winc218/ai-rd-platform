package com.bank.aird.entity;

import com.bank.aird.enums.GitCredentialStatus;
import com.bank.aird.enums.GitCredentialType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 个人 Git 凭据（路径A 核心，对齐 07 §15.2.9）。
 *
 * <p>AES-256-GCM 加密（密钥来自环境变量，不落库）+ 指纹脱敏展示（永不回显明文）。</p>
 */
@Data
@Entity
@Table(name = "user_git_credential")
public class UserGitCredential {
    @Id
    private Long id;

    /** 凭据归属人（=牵头人）。 */
    @Column(nullable = false)
    private Long userId;

    /** 按仓库绑定；为空表示默认凭据。 */
    private Long repoId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private GitCredentialType credentialType = GitCredentialType.PAT;

    /** 加密后的凭据密文（AES-256-GCM）。 */
    @Column(nullable = false, length = 2048)
    private String encryptedSecret;

    /** 凭据指纹（SHA-256 前 8 位），脱敏展示用，永不回显明文。 */
    @Column(nullable = false, length = 64)
    private String secretFingerprint;

    /** 最小权限 scope（如 api,read_repository,write_repository）。 */
    @Column(nullable = false, length = 128)
    private String scope;

    /** 过期时间（PAT 有则填）。 */
    private Instant expiresAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private GitCredentialStatus status = GitCredentialStatus.ACTIVE;

    /** 最近校验时间（调 GitLab /user）。 */
    private Instant lastVerifiedAt;

    private Instant boundAt;
    private Instant revokedAt;
}
