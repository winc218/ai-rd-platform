package com.bank.aird.entity;

import com.bank.aird.enums.PlanStatus;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 需求计划（行内业务容器，planCode 唯一；需求增量填充，1-N）。
 */
@Data
@Entity
@Table(name = "requirement_plan")
public class RequirementPlan {
    @Id
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String planCode;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(name = "plan_year", nullable = false)
    private Integer year;

    @Column(columnDefinition = "TEXT")
    private String description;

    private Long ownerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PlanStatus status = PlanStatus.IN_PROGRESS;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
