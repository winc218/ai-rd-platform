package com.bank.aird.dto.repo;

import com.bank.aird.enums.RepoType;

/**
 * 新建仓库请求（对齐 07 §9.1 / PRD §4G.1）。Git 凭据仅传引用 credentialRef。
 *
 * <p>{@code provider} 为托管平台（GITLAB / GITHUB，大小写不敏感，入库前归一化为大写）。
 * 为 {@code null}/空白时按 GITLAB 处理——与实体默认值、V24 迁移的默认值三者一致，
 * 保证「不传 provider 的老调用方」行为完全不变。</p>
 */
public record RepoCreateRequest(
        String name,
        String repoKey,
        String gitlabUrl,
        String projectId,
        String defaultBranch,
        String responsibility,
        String techStack,
        RepoType type,
        String authMode,
        String credentialRef,
        Long ownerId,
        String provider) {

    /**
     * 兼容构造：不指定托管平台（等价于 {@code provider = null} → GITLAB）。
     *
     * <p>保留它是为了不让「加一个新字段」变成全部既有调用方都要改——本仓有十几处构造点，
     * 一次性全改既放大了 diff，也让「默认值仍走 GitLab」这件事变得不明显。
     * 新代码要用 GitHub 仓库时显式传 provider。</p>
     */
    public RepoCreateRequest(String name, String repoKey, String gitlabUrl, String projectId,
                             String defaultBranch, String responsibility, String techStack,
                             RepoType type, String authMode, String credentialRef, Long ownerId) {
        this(name, repoKey, gitlabUrl, projectId, defaultBranch, responsibility, techStack,
                type, authMode, credentialRef, ownerId, null);
    }
}
