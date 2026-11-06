package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 仓库模块/包清单（记忆与推测的"标尺"，对齐 07 §2.2.2）。UNIQUE(repoId, modulePath)。
 */
@Data
@Entity
@Table(name = "repo_module")
public class RepoModule {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long repoId;

    /** 模块/包路径（如 com.bank.order.pay / src/modules/order）。 */
    @Column(nullable = false, length = 512)
    private String modulePath;

    /** 模块名（如「支付模块」）。 */
    @Column(length = 128)
    private String moduleName;

    /** 模块职责（推测命中的关键依据）。 */
    @Column(length = 1024)
    private String responsibility;

    /** 关键类摘要：[{className,path,summary,role}]（JSON）。 */
    @Column(columnDefinition = "TEXT")
    private String keyClassesJson;

    /** 包前缀（关键词检索用）。 */
    @Column(length = 512)
    private String packagePrefix;

    @Column(nullable = false)
    private Integer sort = 0;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
