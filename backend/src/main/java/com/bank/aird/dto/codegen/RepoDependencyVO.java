package com.bank.aird.dto.codegen;

import com.bank.aird.entity.RepoChangeDependency;

import java.time.Instant;

/**
 * 跨仓库变更依赖视图（对齐 07 §9.6 接口 40 / PRD §4K.1）。
 *
 * <p>{@code from} 仓库变更 → {@code to} 仓库需同步；状态 {@code PENDING}/{@code SYNCED}/{@code IGNORED}。</p>
 */
public record RepoDependencyVO(
        Long id,
        Long requirementId,
        Long fromRepoId,
        String fromRepoKey,
        String fromRepoName,
        Long toRepoId,
        String toRepoKey,
        String toRepoName,
        String type,
        String typeLabel,
        String description,
        String contractRef,
        String status,
        String statusLabel,
        Long operatorId,
        Instant createdAt,
        Instant updatedAt) {

    public static RepoDependencyVO of(RepoChangeDependency d,
                                      String fromRepoKey, String fromRepoName,
                                      String toRepoKey, String toRepoName) {
        return new RepoDependencyVO(
                d.getId(), d.getRequirementId(),
                d.getFromRepoId(), fromRepoKey, fromRepoName,
                d.getToRepoId(), toRepoKey, toRepoName,
                d.getType() == null ? null : d.getType().name(),
                d.getType() == null ? null : d.getType().getLabel(),
                d.getDescription(), d.getContractRef(),
                d.getStatus() == null ? null : d.getStatus().name(),
                d.getStatus() == null ? null : d.getStatus().getLabel(),
                d.getOperatorId(), d.getCreatedAt(), d.getUpdatedAt());
    }
}
