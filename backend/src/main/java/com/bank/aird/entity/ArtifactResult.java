package com.bank.aird.entity;

import com.bank.aird.enums.MergedStageEnum;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 三合并阶段（⑤⑥⑦）文件级结果：每文件一行，达标聚合 = 故事下所有文件 passed=true。
 * 唯一键 (requirementId, stage, userStoryId, fileName) 幂等 upsert。
 */
@Data
@Entity
@Table(name = "artifact_result")
public class ArtifactResult {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long requirementId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private MergedStageEnum stage;

    @Column(nullable = false)
    private Long userStoryId;

    @Column(nullable = false, length = 256)
    private String fileName;

    /** 指标明细 JSON（⑤ blocker/critical/major/minor/score；⑥⑦ caseCount/覆盖率/通过率）。 */
    @Column(columnDefinition = "TEXT")
    private String metricsJson;

    /** 详细评审记录/失败用例明细（懒加载）。 */
    @Column(columnDefinition = "LONGTEXT")
    private String detailText;

    @Column(nullable = false)
    private Boolean passed = false;

    @Column(nullable = false)
    private Integer retryRound = 0;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();

    /** v1.2：本条产物来自 Mock 还是真实模型（历史行默认 MOCK，是真话）。 */
    @Column(name = "ai_mode", length = 8)
    private String aiMode = "MOCK";

    /** v1.2：对应的 {@code skill_execution_log.id}。 */
    @Column(name = "skill_run_id")
    private Long skillRunId;
}
