package com.bank.aird.entity;

import com.bank.aird.enums.EmbeddingMode;
import com.bank.aird.enums.IndexLevel;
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
 * 仓库记忆索引元数据（记忆三层之第 1/2 层，对齐 07 §2.2.4）。
 */
@Data
@Entity
@Table(name = "repo_memory_index")
public class RepoMemoryIndex {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long repoId;

    /** 索引分支（默认 defaultBranch）。 */
    @Column(length = 64)
    private String branch;

    /** 索引对应的 commit（全量/最新增量后）。 */
    @Column(length = 64)
    private String commitSha;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private IndexLevel level = IndexLevel.MODULE;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private IndexStatus status = IndexStatus.NOT_INDEXED;

    @Column(nullable = false)
    private Integer fileCount = 0;

    @Column(nullable = false)
    private Integer moduleCount = 0;

    @Column(nullable = false)
    private Integer vectorCount = 0;

    /** 大文件/向量快照在 OBS 的对象键。 */
    @Column(length = 512)
    private String indexObjectKey;

    /** 索引元数据（语言分布、模块树、生成耗时，JSON）。 */
    @Column(columnDefinition = "TEXT")
    private String metaJson;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private EmbeddingMode embeddingMode = EmbeddingMode.KEYWORD;

    /** embedding 模型名（有则记，无则空）。 */
    @Column(length = 128)
    private String embeddingModel;

    private Instant lastFullIndexAt;
    private Instant lastIncrementalAt;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
