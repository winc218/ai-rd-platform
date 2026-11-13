package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 测试报告（⑧ 阶段产物，Markdown 原文，在线查看优先）。
 */
@Data
@Entity
@Table(name = "test_report")
public class TestReport {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long requirementId;

    @Column(columnDefinition = "LONGTEXT")
    private String contentMarkdown;

    @Column(nullable = false)
    private Integer version = 1;

    /** 产出该版本的生成任务（历史数据为空）。 */
    private Long generationTaskId;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    /** v1.2：本条产物来自 Mock 还是真实模型（历史行默认 MOCK，是真话）。 */
    @Column(name = "ai_mode", length = 8)
    private String aiMode = "MOCK";

    /** v1.2：对应的 {@code skill_execution_log.id}。 */
    @Column(name = "skill_run_id")
    private Long skillRunId;
}
