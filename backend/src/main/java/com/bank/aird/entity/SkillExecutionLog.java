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

    // ---------- v1.2 真实 AI 接入（V23 迁移） ----------

    /** 本次调用的模式：MOCK / REAL（真实接入前为 null，历史行视为 MOCK）。 */
    @Column(name = "ai_mode", length = 8)
    private String aiMode;

    /** 上游 prompt token（Mock 为 null）。 */
    @Column(name = "prompt_tokens")
    private Integer promptTokens;

    /** 上游 completion token（Mock 为 null）。 */
    @Column(name = "completion_tokens")
    private Integer completionTokens;

    /** 上游 finish_reason（{@code length} = 输出被截断）。 */
    @Column(name = "finish_reason", length = 32)
    private String finishReason;

    /** 失败时的错误分类码（{@code AiErrorCode}）。 */
    @Column(name = "error_code", length = 32)
    private String errorCode;

    /** 本次调用使用的模型配置 ID（可空）。 */
    @Column(name = "model_config_id")
    private Long modelConfigId;

    /** 本次调用装配的 Skill ID（方案 §5.6；用于「用了哪个 Skill」可对照）。 */
    @Column(name = "skill_id")
    private Long skillId;
}
