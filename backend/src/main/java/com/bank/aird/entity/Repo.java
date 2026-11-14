package com.bank.aird.entity;

import com.bank.aird.enums.RepoStatus;
import com.bank.aird.enums.RepoType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 仓库注册中心（核心新增，对齐 07 §2.2.1）。
 *
 * <p>Git 凭据仅存引用（{@code credentialRef}），密钥由 K8s Secret / 环境变量注入，库中不存明文。</p>
 */
@Data
@Entity
@Table(name = "repo")
public class Repo {
    @Id
    private Long id;

    /** 仓库显示名（如「订单服务后端」）。 */
    @Column(nullable = false, length = 128)
    private String name;

    /** 仓库业务键（如 order-backend），供分支/MR 命名与关联引用。 */
    @Column(nullable = false, unique = true, length = 64)
    private String repoKey;

    /** 代码托管平台：GITLAB（默认）/ GITHUB。存量仓库一律 GITLAB，见 V24 迁移。 */
    @Column(nullable = false, length = 16)
    private String provider = "GITLAB";

    /** 仓库地址（GitLab 或 GitHub，按 provider 解释）。字段名保留 gitlabUrl 以兼容既有库表与接口。 */
    @Column(nullable = false, length = 512)
    private String gitlabUrl;

    /** GitLab project id / path（API 调用用，可空）。 */
    @Column(length = 64)
    private String projectId;

    /** 默认分支（建分支基线）。 */
    @Column(nullable = false, length = 64)
    private String defaultBranch = "main";

    /** 功能与主要作用（档案来源之一）。 */
    @Column(nullable = false, length = 1024)
    private String responsibility;

    /** 技术栈（如 Java17/SpringBoot3/MySQL）。 */
    @Column(length = 512)
    private String techStack;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RepoType type = RepoType.BACKEND;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RepoStatus status = RepoStatus.ACTIVE;

    /** 认证方式：TOKEN / SSH_KEY。 */
    @Column(nullable = false, length = 32)
    private String authMode = "TOKEN";

    /** 凭据引用（库中只存引用，不存明文）。 */
    @Column(length = 256)
    private String credentialRef;

    /** 仓库负责人（User.id）。 */
    private Long ownerId;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
