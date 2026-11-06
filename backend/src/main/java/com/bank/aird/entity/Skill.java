package com.bank.aird.entity;

import com.bank.aird.enums.SkillStageEnum;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * Skill（Markdown 技能包元数据；stage 为 11 阶段枚举；同阶段唯一默认启用）。
 *
 * <p><b>时间戳（V14 迁移）</b>：{@code createdAt} / {@code updatedAt} 与项目既有实体
 * （{@link Repo} / {@link User}）保持同一风格 —— 使用 {@link Instant} 表达时刻；
 * 由 JPA 生命周期回调 {@link #onCreate()} / {@link #onUpdate()} 自动维护，任何写操作
 * （上传、改绑阶段、设/取消默认、启停、改名称描述、排序）落库时 {@code updatedAt} 必然刷新，
 * 避免逐个 Service 方法手工赋值造成遗漏。</p>
 */
@Data
@Entity
@Table(name = "skill")
public class Skill {
    @Id
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String skillCode;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private SkillStageEnum stage;

    private String defaultVersion;
    private String latestVersion;
    private String obsBucket;
    private String obsPrefix;

    @Column(nullable = false)
    private Boolean enabled = true;

    @Column(nullable = false)
    private Boolean builtin = false;

    @Column(nullable = false)
    private Boolean isDefault = false;

    @Column(nullable = false)
    private Integer sort = 0;

    private String owner;

    // ---------- V14 迁移：时间戳（Skill 管理页「更新时间」列数据来源） ----------

    /** 创建时间（首次落库写入，此后不变）。 */
    @Column(name = "created_at")
    private Instant createdAt;

    /** 更新时间（任一写操作落库时刷新；VO 以 yyyy-MM-dd HH:mm:ss 返回）。 */
    @Column(name = "updated_at")
    private Instant updatedAt;

    /**
     * 首次持久化回调：补全 createdAt / updatedAt。
     *
     * <p>覆盖两条路径：① {@code SkillService.upload} 新建 Skill；② {@code DataInitializer}
     * 播种演示 Skill —— 保证新库首次启动时「更新时间」列即有值，不出现 '-'。</p>
     */
    @PrePersist
    public void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        // 首次落库时 updatedAt 与 createdAt 同值；若业务显式赋过值则尊重显式值
        if (updatedAt == null) {
            updatedAt = now;
        }
    }

    /**
     * 更新回调：任何 UPDATE 语句执行前刷新 updatedAt。
     *
     * <p>覆盖：改绑阶段（rebindStage）、设/取消默认（setDefault）、启用/停用（setEnabled）、
     * 修改名称/描述/负责人（updateMeta）、同阶段拖拽排序（reorder）。</p>
     */
    @PreUpdate
    public void onUpdate() {
        updatedAt = Instant.now();
    }
}
