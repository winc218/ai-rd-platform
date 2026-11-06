package com.bank.aird.enums;

/**
 * Skill 配置侧 11 阶段枚举（区分「生成 Skill」与「评审/执行 Skill」）。
 *
 * <p>流程展示为 8 阶段（{@link MergedStageEnum}），Skill 绑定/管理按 11 阶段分组；
 * 同一阶段下仅允许一个默认启用 Skill。</p>
 */
public enum SkillStageEnum {
    REQUIREMENT_REVIEW(1, "需求评审", "REVIEW"),
    SPEC_GENERATE(2, "需规生成", "GENERATE"),
    SPEC_REVIEW(3, "需规评审", "REVIEW"),
    FEATURE_STORY_GENERATE(4, "特性故事生成", "GENERATE"),
    CODE_GENERATE(5, "代码生成", "GENERATE"),
    CODE_REVIEW(6, "代码评审", "REVIEW"),
    UNIT_TEST_GENERATE(7, "单元测试生成", "GENERATE"),
    UNIT_TEST_VERIFY(8, "单元测试验证", "REVIEW"),
    API_CASE_GENERATE(9, "接口案例生成", "GENERATE"),
    API_TEST(10, "接口测试", "REVIEW"),
    TEST_REPORT(11, "测试报告生成", "GENERATE");

    private final int order;
    private final String label;
    /** GENERATE 生成 / REVIEW 评审或执行。 */
    private final String kind;

    SkillStageEnum(int order, String label, String kind) {
        this.order = order;
        this.label = label;
        this.kind = kind;
    }

    public int getOrder() {
        return order;
    }

    public String getLabel() {
        return label;
    }

    public String getKind() {
        return kind;
    }
}
