package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 审计日志（状态流转与关键操作，全量留存、只读）。
 */
@Data
@Entity
@Table(name = "audit_log")
public class AuditLog {
    @Id
    private Long id;

    private Long requirementId;
    private Long actorId;
    private String actorName;

    @Column(nullable = false, length = 64)
    private String action;

    @Column(length = 32)
    private String stageFrom;

    @Column(length = 32)
    private String stageTo;

    @Column(columnDefinition = "TEXT")
    private String detailJson;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();
}
