package com.bank.aird.entity;

import com.bank.aird.enums.GenerationState;
import com.bank.aird.enums.GenerationTrigger;
import com.bank.aird.enums.MergedStageEnum;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 生成任务单：打回/自动推进的「可观测凭据」。
 *
 * <p>与 {@code stage_approval(REJECT)} 互指（{@code rejectRecordId} ↔ {@code generationTaskId}），
 * 是前端轮询（{@code generation-status}）与产物追溯（{@code spec_document/test_report/feature/user_story.generation_task_id}）
 * 的唯一真源。</p>
 *
 * <p>状态机只允许 PENDING → RUNNING → (SUCCESS | FAILED)；FAILED 经 retry 生成<b>新</b>任务。</p>
 */
@Data
@Entity
@Table(name = "generation_task")
public class GenerationTask {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long requirementId;

    /** SPEC_REVIEW / FEATURE_STORY / TEST_REPORT（复用 8 阶段枚举）。 */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private MergedStageEnum stage;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private GenerationTrigger triggerType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private GenerationState state = GenerationState.PENDING;

    /** 关联 stage_approval.id（action=REJECT）。 */
    private Long rejectRecordId;

    /** 打回原因快照（不可变，生成上下文输入）。 */
    @Column(columnDefinition = "TEXT")
    private String reasonText;

    /** 生成说明：响应了哪条意见 / 本次变更点 / Mock 诚实说明。 */
    @Column(columnDefinition = "TEXT")
    private String revisionNote;

    private Integer versionFrom;
    private Integer versionTo;

    /** 扩展载荷（JSON 文本）：retestStoryIds / targetStage 等。 */
    @Column(columnDefinition = "TEXT")
    private String payloadJson;

    @Column(columnDefinition = "TEXT")
    private String errorMessage;

    private Instant startedAt;
    private Instant finishedAt;
    private Long createdBy;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    /**
     * PENDING/RUNNING → RUNNING，记录开始时间。
     *
     * <p>幂等：{@code startedAt} 只写一次，重复调用不会把「已运行时长」清零
     * （ASYNC 链路会先独立事务提交 RUNNING，再进入任务事务二次调用）。</p>
     */
    public void markRunning() {
        this.state = GenerationState.RUNNING;
        if (this.startedAt == null) {
            this.startedAt = Instant.now();
        }
        this.errorMessage = null;
    }

    /** RUNNING → SUCCESS，回写产物版本与生成说明。 */
    public void markSuccess(Integer versionTo, String revisionNote) {
        this.state = GenerationState.SUCCESS;
        this.versionTo = versionTo;
        this.revisionNote = revisionNote;
        this.finishedAt = Instant.now();
    }

    /** (PENDING|RUNNING) → FAILED，记录错误信息（需求停在 *_GENERATING，可经 retry 恢复）。 */
    public void markFailed(String errorMessage) {
        this.state = GenerationState.FAILED;
        this.errorMessage = errorMessage;
        this.finishedAt = Instant.now();
    }

    public boolean isRunning() {
        return this.state == GenerationState.RUNNING;
    }

    /** 是否仍处于「未结束」态（PENDING/RUNNING），用于判定是否有进行中的生成。 */
    public boolean isPending() {
        return this.state == GenerationState.PENDING;
    }

    public boolean isFinished() {
        return this.state == GenerationState.SUCCESS || this.state == GenerationState.FAILED;
    }
}
