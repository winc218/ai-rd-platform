package com.bank.aird.enums;

import java.util.List;
import java.util.Set;

/**
 * 打回去向（{@code stage_approval.reject_target}）。
 *
 * <p>每个卡点只接受其中一部分取值，合法矩阵见系统设计 §3.1；服务端按阶段做白名单校验。</p>
 */
public enum RejectTarget {
    /** 按意见重新生成（异步，产物版本 +1）。 */
    REGENERATE("按意见重新生成"),
    /** 退回上一节点（③ → ① 需求补充材料；④ → ③ 需规评审）。 */
    BACK_TO_PREV("退回上一节点"),
    /** 转人工编辑（状态原地不动，由人工在线修改后再次复核）。 */
    MANUAL_EDIT("转人工编辑"),
    /** ⑧ 全链重跑（⑤⑥⑦ 重新执行后重出报告）。 */
    RETEST_ALL("全链重跑"),
    /** ⑧ 指定故事返工。 */
    RETEST_STORY("指定故事返工");

    private final String label;

    RejectTarget(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    /** 各卡点允许的去向（顺序即前端展示顺序）。 */
    public static List<RejectTarget> allowedOf(MergedStageEnum stage) {
        if (stage == null) {
            return List.of();
        }
        return switch (stage) {
            case REQUIREMENT_REVIEW -> List.of(REGENERATE, MANUAL_EDIT);
            case SPEC_REVIEW, FEATURE_STORY -> List.of(REGENERATE, BACK_TO_PREV, MANUAL_EDIT);
            case TEST_REPORT -> List.of(RETEST_ALL, RETEST_STORY);
            default -> List.of();
        };
    }

    /** 各卡点缺省去向。 */
    public static RejectTarget defaultOf(MergedStageEnum stage) {
        if (stage == null) {
            return null;
        }
        return switch (stage) {
            case REQUIREMENT_REVIEW, SPEC_REVIEW, FEATURE_STORY -> REGENERATE;
            case TEST_REPORT -> RETEST_ALL;
            default -> null;
        };
    }

    /** 需要额外校验 retestStoryIds 的去向。 */
    public boolean requiresStoryIds() {
        return this == RETEST_STORY;
    }

    /** 会真正触发 AI 生成/重跑的去向（其余为纯状态或纯人工操作）。 */
    public boolean triggersGeneration() {
        return this == REGENERATE || this == RETEST_ALL || this == RETEST_STORY;
    }

    /** 需要被「连续打回阈值」限制的去向（保留人工出口，不限制转人工/退回上一节点）。 */
    public boolean limitedByThreshold() {
        return this == REGENERATE;
    }

    public static Set<RejectTarget> ofStage(MergedStageEnum stage) {
        return Set.copyOf(allowedOf(stage));
    }

    /** 宽松解析（null/空串 → null；非法值抛 IllegalArgumentException 由调用方转 400）。 */
    public static RejectTarget parseOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return valueOf(value.trim().toUpperCase());
    }
}
