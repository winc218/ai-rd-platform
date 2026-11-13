package com.bank.aird.ai;

import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;

/**
 * 一次 AI 调用的上下文（不可变）。
 *
 * @param skillStage      Skill 配置侧阶段（11 阶段粒度，决定取哪个 Skill 的 prompt）
 * @param mergedStage     流程展示侧阶段（8 阶段粒度，用于留痕与状态流转）
 * @param requirementId   需求 ID
 * @param rejectReason    打回意见（可空；非空时需注入 prompt）
 * @param round           轮次（0 = 首次；自闭环重跑时递增）
 * @param generationTaskId 生成任务 ID（可空）
 */
public record AiCallContext(SkillStageEnum skillStage, MergedStageEnum mergedStage,
                            Long requirementId, String rejectReason, int round,
                            Long generationTaskId) {

    /** 首次调用（无打回意见）。 */
    public static AiCallContext of(SkillStageEnum skillStage, MergedStageEnum mergedStage, Long requirementId) {
        return new AiCallContext(skillStage, mergedStage, requirementId, null, 0, null);
    }
}
