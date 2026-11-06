package com.bank.aird.dto.repo;

import com.bank.aird.entity.RepoMemoryChangeLog;

import java.time.Instant;

/**
 * 仓库记忆增量变更记录视图（对齐 07 §9.3 接口 20）。
 */
public record ChangeLogVO(
        Long id,
        Long repoId,
        String fromCommit,
        String toCommit,
        String source,
        String sourceLabel,
        int addedCount,
        int modifiedCount,
        int deletedCount,
        String status,
        String statusLabel,
        String changedFilesJson,
        Instant createdAt) {

    public static ChangeLogVO of(RepoMemoryChangeLog c) {
        return new ChangeLogVO(c.getId(), c.getRepoId(), c.getFromCommit(), c.getToCommit(),
                c.getSource() == null ? null : c.getSource().name(),
                c.getSource() == null ? null : c.getSource().getLabel(),
                c.getAddedCount() == null ? 0 : c.getAddedCount(),
                c.getModifiedCount() == null ? 0 : c.getModifiedCount(),
                c.getDeletedCount() == null ? 0 : c.getDeletedCount(),
                c.getStatus() == null ? null : c.getStatus().name(),
                c.getStatus() == null ? null : c.getStatus().getLabel(),
                c.getChangedFilesJson(), c.getCreatedAt());
    }
}
