package com.bank.aird.dto.repo;

import com.bank.aird.entity.RepoProfile;

import java.time.Instant;

/**
 * 仓库档案视图对象（权威基线）。
 */
public record RepoProfileVO(
        Long id,
        Long repoId,
        String responsibility,
        String techStack,
        String moduleSummaryJson,
        String architectureNotes,
        String source,
        String sourceLabel,
        boolean humanConfirmed,
        Long confirmedBy,
        String confirmedByName,
        Instant confirmedAt,
        Integer version,
        String contentSha256,
        Instant createdAt,
        Instant updatedAt) {

    public static RepoProfileVO of(RepoProfile p, String confirmedByName) {
        return new RepoProfileVO(p.getId(), p.getRepoId(), p.getResponsibility(), p.getTechStack(),
                p.getModuleSummaryJson(), p.getArchitectureNotes(),
                p.getSource() == null ? null : p.getSource().name(),
                p.getSource() == null ? null : p.getSource().getLabel(),
                Boolean.TRUE.equals(p.getHumanConfirmed()),
                p.getConfirmedBy(), confirmedByName, p.getConfirmedAt(), p.getVersion(),
                p.getContentSha256(), p.getCreatedAt(), p.getUpdatedAt());
    }
}
