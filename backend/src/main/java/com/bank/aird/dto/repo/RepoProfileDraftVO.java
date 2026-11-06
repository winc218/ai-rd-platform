package com.bank.aird.dto.repo;

import com.bank.aird.entity.RepoProfileDraft;

import java.time.Instant;

/**
 * 仓库档案草稿视图对象（AI 草拟待确认）。
 */
public record RepoProfileDraftVO(
        Long id,
        Long repoId,
        String draftJson,
        Long basedOnProfileId,
        String status,
        String statusLabel,
        Long generatedByAi,
        String aiModelName,
        Long reviewedBy,
        Instant reviewedAt,
        Instant createdAt) {

    public static RepoProfileDraftVO of(RepoProfileDraft d) {
        return new RepoProfileDraftVO(d.getId(), d.getRepoId(), d.getDraftJson(), d.getBasedOnProfileId(),
                d.getStatus() == null ? null : d.getStatus().name(),
                d.getStatus() == null ? null : d.getStatus().getLabel(),
                d.getGeneratedByAi(), d.getAiModelName(), d.getReviewedBy(), d.getReviewedAt(), d.getCreatedAt());
    }
}
