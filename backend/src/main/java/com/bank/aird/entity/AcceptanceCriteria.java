package com.bank.aird.entity;

import com.bank.aird.enums.AcStatus;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 验收条件（AC，独立结构化条目）。澄清两态 + 独立验收确认字段（互不覆盖）。
 */
@Data
@Entity
@Table(name = "acceptance_criteria")
public class AcceptanceCriteria {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long userStoryId;

    /** AC 编号 AC-{storyCode}-{seq}。 */
    @Column(nullable = false, length = 64)
    private String code;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AcStatus status = AcStatus.NOT_CLARIFIED;

    /** 计划会澄清确认。 */
    private Long clarifiedBy;
    private Instant clarifiedAt;

    /** 演示会验收确认（独立记录，不改变澄清状态）。 */
    private Long acceptedBy;
    private Instant acceptedAt;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
