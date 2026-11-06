package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 应用级元数据（key/value）。
 *
 * <p>当前唯一用途：记录 {@code demo.seed.disabled} 标记。管理员执行过「数据清除」后置为
 * {@code true}，{@code DataInitializer} 启动时优先读该标记并跳过演示数据播种，
 * 从而封死「清完重启又长回来」。管理员可显式恢复（置 {@code false}），重启后重新生效。</p>
 */
@Data
@Entity
@Table(name = "app_meta")
public class AppMeta {

    /** 元数据键（主键）。 */
    @Id
    @Column(nullable = false, length = 64)
    private String metaKey;

    /** 元数据值（当前用 "true"/"false" 表达布尔语义）。 */
    @Column(length = 512)
    private String metaValue;

    /** 最近更新时间。 */
    private Instant updatedAt;
}
