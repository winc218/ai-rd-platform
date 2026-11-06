package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * Skill 执行留痕（含自闭环轮次 round，可完整回放）。
 */
@Data
@Entity
@Table(name = "skill_execution_log")
public class SkillExecutionLog {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long requirementId;

    @Column(length = 32)
    private String stage;

    private Long skillVersionId;
    private String modelName;

    @Column(columnDefinition = "LONGTEXT")
    private String renderedPrompt;

    @Column(columnDefinition = "LONGTEXT")
    private String structuredOutputJson;

    /** PENDING / RUNNING / SUCCESS / FAILED / DEGRADED / VALIDATION_FAILED。 */
    @Column(length = 24)
    private String execStatus;

    @Column(columnDefinition = "LONGTEXT")
    private String execResultJson;

    private Integer latencyMs;

    @Column(name = "round_no", nullable = false)
    private Integer round = 0;

    // ---------- v10.0 扩展（#5 AI 多级容错解析链，对齐 07 §26.5，V13 迁移） ----------

    /** 解析命中降级级别 L1~L5（空 = 非解析类执行记录）。 */
    @Column(name = "parse_level")
    private Integer parseLevel;

    /** 是否发生修复重试（解析失败回喂模型重试，#22=C）。 */
    @Column(nullable = false)
    private Boolean retried = false;

    /** 是否降级（L3+，质量下降）。 */
    @Column(nullable = false)
    private Boolean degraded = false;

    /** 解析耗时（毫秒）。 */
    @Column(name = "parse_cost_ms")
    private Long parseCostMs;

    private Instant startedAt;
    private Instant finishedAt;
}
