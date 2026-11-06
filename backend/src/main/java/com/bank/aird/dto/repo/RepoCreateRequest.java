package com.bank.aird.dto.repo;

import com.bank.aird.enums.RepoType;

/**
 * 新建仓库请求（对齐 07 §9.1 / PRD §4G.1）。Git 凭据仅传引用 credentialRef。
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
        Long ownerId) {
}
