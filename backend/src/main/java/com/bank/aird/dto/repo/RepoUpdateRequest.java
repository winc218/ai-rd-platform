package com.bank.aird.dto.repo;

import com.bank.aird.enums.RepoType;

/**
 * 更新仓库请求（可空字段不覆盖）。repoKey 不可改。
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
        Long ownerId) {
}
