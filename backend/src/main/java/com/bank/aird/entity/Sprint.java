package com.bank.aird.entity;

import com.bank.aird.enums.SprintStatus;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 迭代（挂在用户故事层；与特性无必然绑定）。
 */
@Data
@Entity
@Table(name = "sprint")
public class Sprint {
    @Id
    private Long id;

    /** 迭代编号，如 SPR-2026-05。 */
    @Column(nullable = false, unique = true, length = 64)
    private String code;

    @Column(nullable = false, length = 128)
    private String name;

    private LocalDate startDate;
    private LocalDate endDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private SprintStatus status = SprintStatus.NOT_STARTED;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
