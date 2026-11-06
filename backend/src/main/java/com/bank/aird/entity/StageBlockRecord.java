package com.bank.aird.entity;

import com.bank.aird.enums.BlockActionEnum;
import com.bank.aird.enums.MergedStageEnum;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 自闭环阻断与处置留痕（只追加）。
 */
@Data
@Entity
@Table(name = "stage_block_record")
public class StageBlockRecord {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long requirementId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private MergedStageEnum stage;

    @Column(columnDefinition = "TEXT")
    private String reason;

    @Column(nullable = false)
    private Integer retryRounds = 0;

    @Column(nullable = false)
    private Integer maxRetryRounds = 3;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private BlockActionEnum action;

    @Column(nullable = false)
    private Boolean forcedPass = false;

    /** 放行原因（FORCE_PASS 必填）。 */
    @Column(columnDefinition = "TEXT")
    private String forcedPassReason;

    private Long operatorId;
    private String operatorName;
    private Instant operateTime;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();
}
