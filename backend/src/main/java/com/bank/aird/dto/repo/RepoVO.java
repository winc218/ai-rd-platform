package com.bank.aird.dto.repo;

import com.bank.aird.entity.Repo;

import java.time.Instant;

/**
 * 仓库视图对象。
 */
public record RepoVO(
        Long id,
        String name,
        String repoKey,
        String gitlabUrl,
        String projectId,
        String defaultBranch,
        String responsibility,
        String techStack,
        String type,
        String typeLabel,
        String status,
        String statusLabel,
        String authMode,
        String credentialRef,
        Long ownerId,
        String ownerName,
        long moduleCount,
        boolean hasConfirmedProfile,
        Instant createdAt,
        Instant updatedAt) {

    /** 组装基础字段（ownerName/moduleCount/hasConfirmedProfile 由 Service 补全）。 */
    public static RepoVO base(Repo r, String ownerName, long moduleCount, boolean hasConfirmedProfile) {
        return new RepoVO(r.getId(), r.getName(), r.getRepoKey(), r.getGitlabUrl(), r.getProjectId(),
                r.getDefaultBranch(), r.getResponsibility(), r.getTechStack(),
                r.getType() == null ? null : r.getType().name(),
                r.getType() == null ? null : r.getType().getLabel(),
                r.getStatus() == null ? null : r.getStatus().name(),
                r.getStatus() == null ? null : r.getStatus().getLabel(),
                r.getAuthMode(), r.getCredentialRef(), r.getOwnerId(), ownerName,
                moduleCount, hasConfirmedProfile, r.getCreatedAt(), r.getUpdatedAt());
    }
}
