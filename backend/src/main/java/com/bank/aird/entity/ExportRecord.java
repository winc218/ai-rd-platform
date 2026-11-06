package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 导出版本记录（Excel 清单 / 投产 HTML，供导出历史追溯）。
 */
@Data
@Entity
@Table(name = "export_record")
public class ExportRecord {
    @Id
    private Long id;

    /** SPRINT / REQUIREMENT / RELEASE_PLAN。 */
    @Column(nullable = false, length = 16)
    private String scopeType;

    @Column(nullable = false)
    private Long scopeId;

    @Column(nullable = false)
    private Integer version = 1;

    private Long operatorId;

    @Column(nullable = false)
    private Instant triggerAt = Instant.now();

    /** 如 PLANNING_CONFIRMED / dev / business。 */
    @Column(length = 32)
    private String triggerPhase;

    @Column(nullable = false)
    private Integer rowCount = 0;

    @Column(length = 512)
    private String obsKey;
}
