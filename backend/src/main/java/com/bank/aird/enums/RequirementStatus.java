package com.bank.aird.enums;

/**
 * 需求单状态机（8 阶段需求级 + 阻断/终止/完成终态）。
 *
 * <p>主干：需求待评审(卡点①) → 需求已评审 → 需规生成中 → 需规待评审(卡点③) →
 * 需规已通过 → 特性故事生成中 → 特性故事待确认(卡点④) → 特性故事已确认 →
 * 代码生成评审中(自闭环⑤) → 单测生成验证中(自闭环⑥) → 接口案例测试中(自闭环⑦) →
 * 测试报告生成中 → 测试报告待确认(卡点⑧) → 已完成（终态）。
 * ⑤⑥⑦ 重试超限 → 已阻断(BLOCKED)，人工 放行/重试/终止。</p>
 */
public enum RequirementStatus {
    PENDING_REVIEW("需求待评审", MergedStageEnum.REQUIREMENT_REVIEW, true),
    SUPPLEMENTING("需求补充材料中", MergedStageEnum.REQUIREMENT_REVIEW, false),
    REVIEWED("需求已评审", MergedStageEnum.REQUIREMENT_REVIEW, false),
    SPEC_GENERATING("需规生成中", MergedStageEnum.SPEC_GENERATE, false),
    SPEC_PENDING_REVIEW("需规待评审", MergedStageEnum.SPEC_REVIEW, true),
    SPEC_APPROVED("需规已通过", MergedStageEnum.SPEC_REVIEW, false),
    FEATURE_STORY_GENERATING("特性故事生成中", MergedStageEnum.FEATURE_STORY, false),
    FEATURE_STORY_PENDING_CONFIRM("特性故事待确认", MergedStageEnum.FEATURE_STORY, true),
    FEATURE_STORY_CONFIRMED("特性故事已确认", MergedStageEnum.FEATURE_STORY, false),
    CODE_GEN_REVIEWING("代码生成评审中", MergedStageEnum.CODE_GEN_REVIEW, false),
    UNIT_TEST_VERIFYING("单测生成验证中", MergedStageEnum.UNIT_TEST_VERIFY, false),
    API_CASE_TESTING("接口案例测试中", MergedStageEnum.API_CASE_TEST, false),
    BLOCKED("已阻断", null, false),
    REPORT_GENERATING("测试报告生成中", MergedStageEnum.TEST_REPORT, false),
    REPORT_PENDING_CONFIRM("测试报告待确认", MergedStageEnum.TEST_REPORT, true),
    COMPLETED("已完成", null, false),
    TERMINATED("已终止", null, false);

    private final String label;
    private final MergedStageEnum stage;
    /** 是否处于人工确认卡点（WAITING_CONFIRM 子状态）。 */
    private final boolean waitingConfirm;

    RequirementStatus(String label, MergedStageEnum stage, boolean waitingConfirm) {
        this.label = label;
        this.stage = stage;
        this.waitingConfirm = waitingConfirm;
    }

    public String getLabel() {
        return label;
    }

    public MergedStageEnum getStage() {
        return stage;
    }

    public boolean isWaitingConfirm() {
        return waitingConfirm;
    }

    public boolean isTerminal() {
        return this == COMPLETED || this == TERMINATED;
    }

    /**
     * 当前所处的 8 阶段节点序号（1~8）；已完成返回 8；阻断返回 null（由阻断记录决定停留阶段）。
     */
    public Integer stageOrder() {
        if (this == COMPLETED) {
            return 8;
        }
        return stage == null ? null : stage.getOrder();
    }
}
