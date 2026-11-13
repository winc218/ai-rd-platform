package com.bank.aird.dto.repo;

import com.bank.aird.enums.RepoType;

/**
 * 更新仓库请求（可空字段不覆盖）。repoKey 不可改。
 *
 * <p>{@code provider} 为托管平台（GITLAB / GITHUB，大小写不敏感）。<b>为 {@code null} 表示不修改</b>，
 * 不是「重置为默认」——切换平台是有实际后果的操作（路由会换一整套 API 协议），
 * 不该因为某个调用方没带这个字段就悄悄改回去。</p>
 */
public record RepoUpdateRequest(
        String name,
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

    /** 兼容构造：不修改托管平台（等价于 {@code provider = null}）。 */
    public RepoUpdateRequest(String name, String gitlabUrl, String projectId, String defaultBranch,
                             String responsibility, String techStack, RepoType type,
                             String authMode, String credentialRef, Long ownerId) {
        this(name, gitlabUrl, projectId, defaultBranch, responsibility, techStack, type,
                authMode, credentialRef, ownerId, null);
    }
}
