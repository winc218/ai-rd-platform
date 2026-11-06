package com.bank.aird.entity;

import com.bank.aird.enums.DepStatus;
import com.bank.aird.enums.DependencyType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 跨仓库变更依赖（决策10，对齐 07 §2.2.6）。from 变更 → to 需同步。
 */
@Data
@Entity
@Table(name = "repo_change_dependency")
public class RepoChangeDependency {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long requirementId;

    @Column(nullable = false)
    private Long fromRepoId;

    @Column(nullable = false)
    private Long toRepoId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private DependencyType type = DependencyType.API_CONTRACT;

    /** 变更依赖说明。 */
    @Column(length = 1024)
    private String description;

    /** 契约引用（接口路径/字段名）。 */
    @Column(length = 512)
    private String contractRef;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private DepStatus status = DepStatus.PENDING;

    private Long operatorId;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
