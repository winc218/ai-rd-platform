package com.bank.aird.entity;

import com.bank.aird.enums.ProfileSource;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 仓库档案（人工确认过的权威基线，唯一 Active，对齐 07 §2.2.3）。
 *
 * <p>{@code humanConfirmed=true} 才作为推理基线（决策8）。</p>
 */
@Data
@Entity
@Table(name = "repo_profile")
public class RepoProfile {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long repoId;

    /** 仓库总职责（人工确认口径）。 */
    @Column(length = 1024)
    private String responsibility;

    @Column(length = 512)
    private String techStack;

    /** 模块清单与职责快照（RepoModule 的确认快照，JSON）。 */
    @Column(columnDefinition = "TEXT")
    private String moduleSummaryJson;

    /** 架构约定/规范（"应然"约定：命名、分层、禁止项）。 */
    @Column(columnDefinition = "TEXT")
    private String architectureNotes;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ProfileSource source = ProfileSource.AI_DRAFTED;

    /** 是否已人工确认（必须为 true 才作为推理基线）。 */
    @Column(nullable = false)
    private Boolean humanConfirmed = false;

    private Long confirmedBy;
    private Instant confirmedAt;

    /** 版本号（每次确认 +1）。 */
    @Column(nullable = false)
    private Integer version = 1;

    /** 内容哈希（变更检测）。 */
    @Column(length = 64)
    private String contentSha256;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
