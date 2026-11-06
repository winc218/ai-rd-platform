package com.bank.aird.entity;

import com.bank.aird.enums.ReleaseStatus;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 投产计划（状态机：草稿→待确认→已确认→已投产→已归档）。
 */
@Data
@Entity
@Table(name = "release_plan")
public class ReleasePlan {
    @Id
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String releaseCode;

    @Column(nullable = false, length = 128)
    private String name;

    private LocalDate releaseDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ReleaseStatus status = ReleaseStatus.DRAFT;

    private Long createdBy;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
