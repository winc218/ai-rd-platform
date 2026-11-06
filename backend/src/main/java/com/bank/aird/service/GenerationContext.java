package com.bank.aird.service;

import com.bank.aird.enums.MergedStageEnum;

import java.util.List;

/**
 * 生成上下文：打回意见进入生成链路的唯一载体（不可变）。
 *
 * <p>由 {@link StageRejectService} 在打回事务内构造，随 {@link GenerationDispatcher} 传到
 * {@link GenerationOrchestrator}。{@code reason} 是打回原因的<b>快照</b>（来源
 * {@code generation_task.reasonText}），{@code versionFrom} 用于计算新版本号，
 * {@code retestStoryIds} 用于 ⑧ 指定故事返工/⑫⑬ 指定不合格故事。</p>
 *
 * @param requirementId    需求 ID
 * @param stage            生成所属阶段（SPEC_REVIEW / FEATURE_STORY / TEST_REPORT）
 * @param generationTaskId 生成任务 ID（PENDING 任务单，已与打回同事务落库）
 * @param reason           打回原因快照；首次自动生成时为 null
 * @param rejectSeq        该次打回在本阶段内的序号（1 起；首次生成为 0）
 * @param versionFrom      生成前产物版本（用于 +1 与 revisionNote 文案）
 * @param retestStoryIds   ⑧/⑫⑬ 指定返工故事；为空表示全量
 */
public record GenerationContext(
        Long requirementId,
        MergedStageEnum stage,
        Long generationTaskId,
        String reason,
        int rejectSeq,
        Integer versionFrom,
        List<Long> retestStoryIds) {

    /** 规范化：故事集合永不为 null（避免下游 NPE），并做不可变拷贝。 */
    public GenerationContext {
        retestStoryIds = retestStoryIds == null ? List.of() : List.copyOf(retestStoryIds);
    }

    /** 是否带打回意见（决定 ③ 需规是否追加「本次修订说明」章节）。 */
    public boolean hasRejectReason() {
        return reason != null && !reason.isBlank();
    }

    /** 是否为「只返工指定故事」的局部重跑。 */
    public boolean isPartialRetest() {
        return !retestStoryIds.isEmpty();
    }

    /** 与系统设计 class-diagram 对齐的语义方法名：是否属于 ⑧ 重跑链路。 */
    public boolean isRetest() {
        return stage == MergedStageEnum.TEST_REPORT;
    }

    /** 首次自动生成（无打回意见）。 */
    public static GenerationContext initial(Long requirementId, MergedStageEnum stage,
                                            Long generationTaskId, Integer versionFrom) {
        return new GenerationContext(requirementId, stage, generationTaskId, null, 0, versionFrom, List.of());
    }
}
