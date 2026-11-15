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

    /**
     * PENDING / RUNNING / SUCCESS / FAILED / DEGRADED / VALIDATION_FAILED / UNKNOWN。
     *
     * <p>{@code UNKNOWN} = 写入方没给「要不要人工确认」的结论（{@code needsHumanConfirm} 为 null），
     * 不是失败、也不是降级。读侧（{@code AiRunQueryService}）只跳过 {@code FAILED}，
     * 所以这一档的留痕仍在统计与展示里；把它并进 {@code FAILED} 会让这条记录整个消失。
     * 取值定义见 {@code AiRunRecorder} 与 {@code ParseQualityRecorder} 两处同名常量。</p>
     */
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

    /**
     * 解析级别的三态：{@code APPLIED} / {@code NOT_APPLICABLE} / {@code UNKNOWN}（V29 迁移）。
     *
     * <p><b>为什么不给默认值</b>：三态里「不知道」是一个合法取值（{@code UNKNOWN}），
     * 而「没人写」不是。给默认值会让这两件事长得一模一样，等于把 {@code retried} 的旧毛病
     * 挪个位置。列可空、无默认值，此后任何 {@code NULL} 都只可能是漏写，可查。</p>
     */
    @Column(name = "parse_level_state", length = 16)
    private String parseLevelState;

    /**
     * 是否发生修复重试（解析失败回喂模型重试，#22=C）。
     *
     * <p><b>为什么可空</b>：{@code false} 是「知道、没重试」，{@code null} 是「不知道」。
     * 原来 {@code nullable=false} + {@code = false} 把两者压成一个，于是「这条路径压根没有
     * 解析链」和「解析过了但没重试」在库里长得一样，重试率的分母里就混进了沉默。
     * V29 已把列改成可空（{@code MODIFY COLUMN retried BOOLEAN NULL}），实体同步去掉默认值。</p>
     */
    @Column(nullable = true)
    private Boolean retried;

    /** 是否降级（L3+，质量下降）。同样三态：{@code null} = 不知道。 */
    @Column(nullable = true)
    private Boolean degraded;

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
