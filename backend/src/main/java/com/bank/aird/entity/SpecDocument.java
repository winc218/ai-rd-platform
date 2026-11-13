package com.bank.aird.entity;

import com.bank.aird.enums.DocStatus;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 需求规格说明书（需规文档：富文本源 + Markdown + 版本）。
 */
@Data
@Entity
@Table(name = "spec_document")
public class SpecDocument {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long requirementId;

    private Long templateId;

    @Column(columnDefinition = "LONGTEXT")
    private String contentHtml;

    @Column(columnDefinition = "LONGTEXT")
    private String contentMarkdown;

    @Column(nullable = false)
    private Integer version = 1;

    private String docxObjectKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private DocStatus status = DocStatus.GENERATED;

    private Long lastEditedBy;

    /** 产出该版本的生成任务（历史数据为空 → 前端显示「历史版本（无生成说明）」）。 */
    private Long generationTaskId;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();

    /** v1.2：本条产物来自 Mock 还是真实模型（历史行默认 MOCK，是真话）。 */
    @Column(name = "ai_mode", length = 8)
    private String aiMode = "MOCK";

    /** v1.2：对应的 {@code skill_execution_log.id}（一次模型调用一行）。 */
    @Column(name = "skill_run_id")
    private Long skillRunId;
}
