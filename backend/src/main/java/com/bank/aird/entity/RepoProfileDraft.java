package com.bank.aird.entity;

import com.bank.aird.enums.DraftStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 仓库档案草稿（AI 草拟，待确认态，对齐 07 §2.2.3）。
 *
 * <p>AI 只产出草稿；必须人工确认后才生成/更新 {@link RepoProfile}。</p>
 */
@Data
@Entity
@Table(name = "repo_profile_draft")
public class RepoProfileDraft {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long repoId;

    /** AI 草拟的档案内容（含 modules[]/responsibility/techStack，JSON）。 */
    @Column(columnDefinition = "TEXT")
    private String draftJson;

    /** 基于哪个已确认档案版本草拟。 */
    private Long basedOnProfileId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private DraftStatus status = DraftStatus.PENDING;

    /** 生成用 AI 模型配置 id。 */
    private Long generatedByAi;

    @Column(length = 128)
    private String aiModelName;

    private Long reviewedBy;
    private Instant reviewedAt;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();
}
