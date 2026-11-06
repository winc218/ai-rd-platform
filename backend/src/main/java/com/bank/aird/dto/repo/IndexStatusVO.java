package com.bank.aird.dto.repo;

import com.bank.aird.entity.RepoMemoryIndex;

import java.time.Instant;

/**
 * 仓库记忆索引状态视图（对齐 07 §9.3 接口 18）。
 */
public record IndexStatusVO(
        Long id,
        Long repoId,
        String branch,
        String commitSha,
        String level,
        String status,
        String statusLabel,
        int fileCount,
        int moduleCount,
        int vectorCount,
        String indexObjectKey,
        String embeddingMode,
        String embeddingModeLabel,
        String embeddingModel,
        Instant lastFullIndexAt,
        Instant lastIncrementalAt,
        String metaJson) {

    public static IndexStatusVO of(RepoMemoryIndex i) {
        return new IndexStatusVO(
                i.getId(),
                i.getRepoId(),
                i.getBranch(),
                i.getCommitSha(),
                i.getLevel() == null ? null : i.getLevel().name(),
                i.getStatus() == null ? null : i.getStatus().name(),
                i.getStatus() == null ? null : i.getStatus().getLabel(),
                i.getFileCount() == null ? 0 : i.getFileCount(),
                i.getModuleCount() == null ? 0 : i.getModuleCount(),
                i.getVectorCount() == null ? 0 : i.getVectorCount(),
                i.getIndexObjectKey(),
                i.getEmbeddingMode() == null ? null : i.getEmbeddingMode().name(),
                i.getEmbeddingMode() == null ? null : i.getEmbeddingMode().getLabel(),
                i.getEmbeddingModel(),
                i.getLastFullIndexAt(),
                i.getLastIncrementalAt(),
                i.getMetaJson());
    }
}
