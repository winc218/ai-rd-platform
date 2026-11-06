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
 * 需求 ↔ 仓库关联（需求级粗定，对齐 07 §2.2.5）。UNIQUE(requirementId, repoId)。
 *
 * <p>AI 推测（{@code source=AI}）+ 人工指定（{@code source=MANUAL}）+ 人工覆盖留痕。</p>
 */
@Data
@Entity
@Table(name = "req_repo_link")
public class ReqRepoLink {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long requirementId;

    @Column(nullable = false)
    private Long repoId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private LinkSource source = LinkSource.AI;

    /** 推测理由（可解释）。 */
    @Column(length = 1024)
    private String reason;

    /** 置信度 0~1（AI 推测）。 */
    @Column(precision = 5, scale = 4)
    private BigDecimal confidence;

    /** 命中模块列表（[{modulePath,score,reason}]，JSON）。 */
    @Column(columnDefinition = "TEXT")
    private String matchedModulesJson;

    /** 是否被人工改过（留痕标记）。 */
    @Column(nullable = false)
    private Boolean humanOverridden = false;

    /** AI 原建议快照（人工改后保留，作优化燃料，JSON）。 */
    @Column(columnDefinition = "TEXT")
    private String aiSuggestedRepoJson;

    private Long createdBy;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
