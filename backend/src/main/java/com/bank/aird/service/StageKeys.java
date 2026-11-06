package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.enums.MergedStageEnum;

/**
 * 卡点短名 → {@link MergedStageEnum} 的唯一映射（Controller / Service 共用，避免多处 switch 漂移）。
 */
public final class StageKeys {

    private StageKeys() {
    }

    /** 解析前端传入的阶段短名（REQ_REVIEW / SPEC_REVIEW / FEATURE_STORY / TEST_REPORT）。 */
    public static MergedStageEnum toEnum(String stageKey) {
        if (stageKey == null || stageKey.isBlank()) {
            throw new BusinessException(400, "非法确认阶段: 空值");
        }
        return switch (stageKey.trim().toUpperCase()) {
            case "REQ_REVIEW", "REQUIREMENT_REVIEW" -> MergedStageEnum.REQUIREMENT_REVIEW;
            case "SPEC_REVIEW" -> MergedStageEnum.SPEC_REVIEW;
            case "FEATURE_STORY" -> MergedStageEnum.FEATURE_STORY;
            case "TEST_REPORT" -> MergedStageEnum.TEST_REPORT;
            default -> throw new BusinessException(400, "非法确认阶段: " + stageKey
                    + "（合法值：REQ_REVIEW/SPEC_REVIEW/FEATURE_STORY/TEST_REPORT）");
        };
    }
}
