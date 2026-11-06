package com.bank.aird.entity;

import com.bank.aird.enums.DecisionEnum;
import com.bank.aird.enums.RequirementStatus;
import jakarta.persistence.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 需求单（8 阶段需求级状态机 + 里程碑 + 评分）。
 */
@Data
@Entity
@Table(name = "requirement")
public class Requirement {
    @Id
    private Long id;

    /** 需求编号 REQ-{planCode}-{seq}，系统生成、人工不可改。 */
    @Column(nullable = false, unique = true, length = 128)
    private String code;

    @Column(nullable = false, length = 256)
    private String title;

    @Column(columnDefinition = "LONGTEXT")
    private String contentText;

    private String sourceFilename;
    private String sourceUrl;

    private Long planId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private RequirementStatus status = RequirementStatus.PENDING_REVIEW;

    private BigDecimal totalScore;

    @Column(name = "p0_unclosed", nullable = false)
    private Integer p0Unclosed = 0;

    @Column(name = "p1_unclosed", nullable = false)
    private Integer p1Unclosed = 0;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private DecisionEnum decision;

    /** 里程碑：计划开发/提测/投产日期。 */
    private LocalDate planDevDate;
    private LocalDate planTestDate;
    private LocalDate planReleaseDate;

    private Long submitterId;
    private Long currentOwnerId;

    /** 需求级自闭环重试上限覆盖（可空，优先级最高）。 */
    private Integer autoloopMaxRetry;

    /** 是否已归档（在办/已归档标签页）。 */
    @Column(nullable = false)
    private Boolean archived = false;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
