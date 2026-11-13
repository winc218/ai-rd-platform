package com.bank.aird.dto.repo;

import com.bank.aird.entity.Repo;
import com.bank.aird.enums.RepoProvider;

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
        Instant updatedAt,
        /** 托管平台代码：GITLAB / GITHUB（老数据可能为 null，此处已归一化为 GITLAB）。 */
        String provider,
        /** 托管平台显示名（GitLab / GitHub），与 typeLabel/statusLabel 的既有约定一致。 */
        String providerLabel) {

    /** 组装基础字段（ownerName/moduleCount/hasConfirmedProfile 由 Service 补全）。 */
    public static RepoVO base(Repo r, String ownerName, long moduleCount, boolean hasConfirmedProfile) {
        return new RepoVO(r.getId(), r.getName(), r.getRepoKey(), r.getGitlabUrl(), r.getProjectId(),
                r.getDefaultBranch(), r.getResponsibility(), r.getTechStack(),
                r.getType() == null ? null : r.getType().name(),
                r.getType() == null ? null : r.getType().getLabel(),
                r.getStatus() == null ? null : r.getStatus().name(),
                r.getStatus() == null ? null : r.getStatus().getLabel(),
                r.getAuthMode(), r.getCredentialRef(), r.getOwnerId(), ownerName,
                moduleCount, hasConfirmedProfile, r.getCreatedAt(), r.getUpdatedAt(),
                // 与实体默认值一致：provider 为空/非法一律按 GITLAB 呈现。
                // 不能让 null 透到前端——列表页会把「看不出平台」和「GitLab」显示成两种样子，
                // 而路由侧本来就是按 GITLAB 处理的，两处口径必须一致。
                displayProvider(r.getProvider()),
                RepoProvider.labelOf(r.getProvider()));
    }

    private static String displayProvider(String raw) {
        RepoProvider p;
        try {
            p = RepoProvider.parseOrNull(raw);
        } catch (IllegalArgumentException e) {
            p = null;
        }
        return (p == null ? RepoProvider.GITLAB : p).name();
    }
}
