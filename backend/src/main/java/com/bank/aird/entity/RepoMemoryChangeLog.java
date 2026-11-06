package com.bank.aird.entity;

import com.bank.aird.enums.ChangeSource;
import com.bank.aird.enums.IndexStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 仓库记忆增量更新记录（记忆三层之第 3 层，对齐 07 §2.2.4）。
 */
@Data
@Entity
@Table(name = "repo_memory_change_log")
public class RepoMemoryChangeLog {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long repoId;

    @Column(length = 64)
    private String fromCommit;

    @Column(length = 64)
    private String toCommit;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ChangeSource source = ChangeSource.MANUAL;

    /** 变化文件清单（added/modified/deleted，JSON）。 */
    @Column(columnDefinition = "TEXT")
    private String changedFilesJson;

    @Column(nullable = false)
    private Integer addedCount = 0;

    @Column(nullable = false)
    private Integer modifiedCount = 0;

    @Column(nullable = false)
    private Integer deletedCount = 0;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private IndexStatus status = IndexStatus.INCREMENTAL;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();
}
