package com.bank.aird.entity;

import com.bank.aird.enums.SubmitTestStatus;
import com.bank.aird.enums.UatStatus;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 特性级 12/13 阶段记录（提测/UAT，一特性一条；操作留痕）。
 *
 * <p>V16 新增 ⑫提测退回 / ⑬UAT 退回字段：退回人、时间、原因、轮次、指定不合格故事。
 * 退回不覆盖历史（重提时保留 {@code *_reject_round}，原因追加进审计）。</p>
 */
@Data
@Entity
@Table(name = "feature_phase_record")
public class FeaturePhaseRecord {
    @Id
    private Long id;

    @Column(nullable = false, unique = true)
    private Long featureId;

    @Column(nullable = false)
    private Long requirementId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private SubmitTestStatus submitTestStatus = SubmitTestStatus.NOT_SUBMITTED;

    private Instant submitTestTime;
    private Long submitTestOperatorId;
    private String submitTestOperatorName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private UatStatus uatStatus = UatStatus.NOT_DONE;

    private Instant uatCompleteTime;
    private Long uatOperatorId;
    private String uatOperatorName;

    // ---------- ⑫ 提测退回留痕（V16） ----------
    private Instant submitTestRejectTime;
    private Long submitTestRejectOperatorId;
    private String submitTestRejectOperatorName;

    @Column(columnDefinition = "TEXT")
    private String submitTestRejectReason;

    @Column(nullable = false)
    private Integer submitTestRejectRound = 0;

    /** 指定不合格故事 ID（逗号分隔，最多 512 字符）。 */
    @Column(length = 512)
    private String submitTestRejectStoryIds;

    // ---------- ⑬ UAT 退回留痕（V16） ----------
    private Instant uatRejectTime;
    private Long uatRejectOperatorId;
    private String uatRejectOperatorName;

    @Column(columnDefinition = "TEXT")
    private String uatRejectReason;

    @Column(nullable = false)
    private Integer uatRejectRound = 0;

    @Column(length = 512)
    private String uatRejectStoryIds;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
