package com.bank.aird.entity;

import com.bank.aird.enums.LinkSource;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 用户故事 ↔ 仓库关联（故事级精调，精确到模块，对齐 07 §2.2.5）。
 * UNIQUE(userStoryId, repoId, modulePath)。
 */
@Data
@Entity
@Table(name = "story_repo_link")
public class StoryRepoLink {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long userStoryId;

    @Column(nullable = false)
    private Long repoId;

    /** 精确到模块（决策6：深到模块/包级）。 */
    @Column(length = 512)
    private String modulePath;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private LinkSource source = LinkSource.AI;

    @Column(length = 1024)
    private String reason;

    @Column(precision = 5, scale = 4)
    private BigDecimal confidence;

    @Column(nullable = false)
    private Boolean humanOverridden = false;

    @Column(columnDefinition = "TEXT")
    private String aiSuggestedRepoJson;

    private Long createdBy;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
