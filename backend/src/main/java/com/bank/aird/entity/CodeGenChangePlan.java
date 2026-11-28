package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 一次生成任务的「改动计划」（P0-1，V47）。
 *
 * <h3>它解决什么</h3>
 * <p>⑤ 现在一被调用就跑到推送，人只能在既成事实之后判断好坏：注释里记着两次真实事故——
 * 绕过 ④ 确认烧掉 {@code 42.9 万 token}（{@code PlatformGenCoordinator:227-228}）、
 * 两次调用烧掉 {@code 484,097 token} 而仓库一行代码没进（同文件 {@code :234-236}）。
 * 计划层是<b>最便宜的止损点</b>：在花钱之前让人看一眼"要改哪些文件"。</p>
 *
 * <h3>为什么字段叫 {@code changePlanId} 而不是 {@code planId}</h3>
 * <p>{@code CodeGenTask.planId} <b>已经被投产计划占用</b>（值是 {@code requirement.getPlanId()}，
 * 实体 {@link RequirementPlan}）。同一条任务行上出现两个"计划"，编译不会报错，
 * 只会在某天有人读日志时把两者搞混。所以本需求一律用 {@code changePlan*} 命名。</p>
 *
 * <h3>为什么同时存 {@code keep_paths_json} 与行上的 {@code kept}</h3>
 * <p>{@code kept} 是可变的勾选态（人还会点）；{@code keep_paths_json} 是<b>确认那一刻的快照</b>。
 * 生成只读快照——否则确认后有人再点一下勾选框，就会改掉一次已经在跑的生成的判定依据。</p>
 */
@Data
@Entity
@Table(name = "code_gen_plan")
public class CodeGenChangePlan {

    /** 计划状态：等人确认 / 已确认（正在或已经生成）/ 人主动放弃。 */
    public static final String PENDING = "PENDING";
    public static final String CONFIRMED = "CONFIRMED";
    public static final String ABANDONED = "ABANDONED";

    @Id
    private Long id;

    /** 一任务一份当前计划（唯一约束 {@code uk_code_gen_plan_task}）。 */
    @Column(name = "task_id", nullable = false)
    private Long taskId;

    @Column(name = "status", nullable = false, length = 16)
    private String status = PENDING;

    /**
     * 确认那一刻人保留的路径清单（JSON 数组）。<b>生成判越界只读它</b>。
     *
     * <p>未确认时为 null；确认后不再变动。</p>
     */
    @Lob
    @Column(name = "keep_paths_json")
    private String keepPathsJson;

    /**
     * 生成时模型多产出的路径（{@code 、}分隔）。
     *
     * <p><b>不能用 TEXT + 不截断</b>：与 V46 的 {@code file_retry_extra_files} 同口径——
     * 路径长度不可控，MySQL 严格模式下超列宽会直接抛错，让一次<b>成功</b>的生成因为"记账太长"而失败。
     * 写入端负责截断并写「等 N 个」。</p>
     */
    @Column(name = "extra_discarded", length = 2000)
    private String extraDiscarded;

    /** 计划那次调用的模型名（与 {@code skill_execution_log.model_name} 同源，可追原文）。 */
    @Column(name = "model_name", length = 128)
    private String modelName;

    /** 指向计划那次调用的留痕 id（前端据此读 aiMode / token / 原文）。 */
    @Column(name = "skill_run_id")
    private Long skillRunId;

    @Column(name = "confirmed_by", length = 64)
    private String confirmedBy;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    /** 是否还在等人确认（只有这一态可以被确认/放弃）。 */
    public boolean isPending() {
        return PENDING.equals(status);
    }
}
