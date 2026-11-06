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
}
