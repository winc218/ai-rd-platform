package com.bank.aird.enums;

import java.util.List;

/**
 * 流程展示/编排侧 8 阶段枚举（需求级）。
 *
 * <p>4 个人工确认卡点：①需求评审(REQ_MANAGER) ③需规评审(DEVELOPER)
 * ④特性故事生成(REQ_MANAGER) ⑧测试报告生成(QA)；
 * ② 与 ⑤⑥⑦ 为 AI 自动流转（⑤⑥⑦ 自闭环，无人工评审）。</p>
 *
 * <p>⑧ 的确认角色为 QA：测试报告是否达标由测试方判定，开发不再具备确认权
 * （与 {@code V18__qa_owns_report_confirm.sql} 的 role_menu 授权保持一致）。</p>
 */
public enum MergedStageEnum {
    REQUIREMENT_REVIEW(1, "需求评审", false, true, "req:confirm", RoleEnum.REQ_MANAGER, "确认评审通过"),
    SPEC_GENERATE(2, "需规生成", false, false, null, null, null),
    SPEC_REVIEW(3, "需规评审", false, true, "spec:confirm", RoleEnum.DEVELOPER, "确认需规"),
    FEATURE_STORY(4, "特性故事生成", false, true, "feature:confirm", RoleEnum.REQ_MANAGER, "确认特性与故事"),
    CODE_GEN_REVIEW(5, "代码生成+评审", true, false, null, null, null),
    UNIT_TEST_VERIFY(6, "单测生成+验证", true, false, null, null, null),
    API_CASE_TEST(7, "接口案例生成+测试", true, false, null, null, null),
    TEST_REPORT(8, "测试报告生成", false, true, "report:confirm", RoleEnum.QA, "确认完成全流程");

    private final int order;
    private final String label;
    /** 是否自闭环合并阶段（⑤⑥⑦）。 */
    private final boolean autoLoop;
    /** 是否人工确认卡点（①③④⑧）。 */
    private final boolean confirmGate;
    /** 卡点按钮权限点。 */
    private final String confirmPermission;
    /** 卡点确认角色。 */
    private final RoleEnum confirmRole;
    /** 卡点确认按钮文案。 */
    private final String confirmButtonText;

    MergedStageEnum(int order, String label, boolean autoLoop, boolean confirmGate,
                    String confirmPermission, RoleEnum confirmRole, String confirmButtonText) {
        this.order = order;
        this.label = label;
        this.autoLoop = autoLoop;
        this.confirmGate = confirmGate;
        this.confirmPermission = confirmPermission;
        this.confirmRole = confirmRole;
        this.confirmButtonText = confirmButtonText;
    }

    public int getOrder() {
        return order;
    }

    public String getLabel() {
        return label;
    }

    public boolean isAutoLoop() {
        return autoLoop;
    }

    public boolean isConfirmGate() {
        return confirmGate;
    }

    public String getConfirmPermission() {
        return confirmPermission;
    }

    public RoleEnum getConfirmRole() {
        return confirmRole;
    }

    public String getConfirmButtonText() {
        return confirmButtonText;
    }

    public static MergedStageEnum byOrder(int order) {
        for (MergedStageEnum e : values()) {
            if (e.order == order) {
                return e;
            }
        }
        throw new IllegalArgumentException("非法阶段序号: " + order);
    }

    /** 该合并阶段编排所需的 Skill 11 阶段（有序：生成 → 评审/执行）。 */
    public List<SkillStageEnum> skillStages() {
        return switch (this) {
            case REQUIREMENT_REVIEW -> List.of(SkillStageEnum.REQUIREMENT_REVIEW);
            case SPEC_GENERATE -> List.of(SkillStageEnum.SPEC_GENERATE);
            case SPEC_REVIEW -> List.of(SkillStageEnum.SPEC_REVIEW);
            case FEATURE_STORY -> List.of(SkillStageEnum.FEATURE_STORY_GENERATE);
            case CODE_GEN_REVIEW -> List.of(SkillStageEnum.CODE_GENERATE, SkillStageEnum.CODE_REVIEW);
            case UNIT_TEST_VERIFY -> List.of(SkillStageEnum.UNIT_TEST_GENERATE, SkillStageEnum.UNIT_TEST_VERIFY);
            case API_CASE_TEST -> List.of(SkillStageEnum.API_CASE_GENERATE, SkillStageEnum.API_TEST);
            case TEST_REPORT -> List.of(SkillStageEnum.TEST_REPORT);
        };
    }
}
