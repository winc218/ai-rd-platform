package com.bank.aird.entity;

import com.bank.aird.enums.EscalationLevel;
import com.bank.aird.enums.RejectTarget;
import com.bank.aird.enums.StageAction;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 阶段审批留痕（4 个人工确认卡点的确认/打回/回滚，只追加、不可篡改）。
 *
 * <p>打回指令（去向 / 目标阶段 / 第几次 / 生成任务 / 升级级别 / 响应时间）复用本表，
 * 不新建独立打回表，目的是让「③ 打回 → AI 重生成完成 → ③ 确认通过」在时间线上天然有序
 * （见系统设计 §2.6）。新列全部 nullable，历史行无需回填。</p>
 */
@Data
@Entity
@Table(name = "stage_approval")
public class StageApproval {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long requirementId;

    @Column(nullable = false, length = 32)
    private String stage;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private StageAction action;

    private Long operatorId;
    private String operatorName;
    private String operatorRole;

    @Column(nullable = false)
    private Instant operateTime = Instant.now();

    @Column(name = "comment_text", columnDefinition = "TEXT")
    private String comment;

    // ---------- V16：打回指令扩展（全部 nullable，历史行不关心） ----------

    /** 打回去向（仅 action=REJECT 有值；历史 REJECT 行可为空，视作「原地重生成」）。 */
    @Enumerated(EnumType.STRING)
    @Column(length = 24)
    private RejectTarget rejectTarget;

    /** 显式目标阶段（MANUAL_EDIT / BACK_TO_PREV 时由服务端推导后落库）。 */
    @Column(length = 32)
    private String targetStage;

    /** 该次打回在其 stage 内的序号（写入时 = 连续打回数 + 1，此后不变的事件快照）。 */
    private Integer rejectSeq;

    /** 关联生成任务（generation_task.id）。 */
    private Long generationTaskId;

    /** 升级级别快照：NONE / WARN / FORCED_MANUAL。 */
    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private EscalationLevel escalationLevel;

    /** 生成任务响应完成时间（= 该条打回意见被闭环的时间）。 */
    private Instant respondedAt;
}
