package com.bank.aird.enums;

/**
 * 人工卡点类型（cardType，对齐 07 §0.6.2 / §18.3 / PRD §4F.4、§4M.1）。
 *
 * <p>沿用<b>历史编号</b>、不重排，共 <b>6 处</b>人工卡点：①③④⑧ + 卡点⑤ {@code LOCAL_CODE_GEN_CONFIRM}
 * + 卡点⑥ {@code CODE_REVIEW_APPROVE}。卡点⑤/⑥ 均落点阶段⑤ {@code CODE_GEN_REVIEW}（前段 / 尾段）。</p>
 *
 * <p>与 {@code StageConfirmService} 既有「字符串 cardType」常量一一对应，本枚举作为收敛载体，
 * 供 T08（认领卡点 {@code CODE_REVIEW_APPROVE}）与既有 {@code LOCAL_CODE_GEN_CONFIRM} 复用，
 * <b>不改变既有卡点语义</b>。</p>
 */
public enum StageCardType {
    REQ_REVIEW("REQ_REVIEW", "需求评审确认", MergedStageEnum.REQUIREMENT_REVIEW),
    SPEC_REVIEW("SPEC_REVIEW", "需规评审确认", MergedStageEnum.SPEC_REVIEW),
    FEATURE_STORY("FEATURE_STORY", "特性与用户故事确认", MergedStageEnum.FEATURE_STORY),
    /** 卡点⑤：模式B 本地生成确认（阶段⑤前段）。 */
    LOCAL_CODE_GEN_CONFIRM("LOCAL_CODE_GEN_CONFIRM", "模式B 本地生成确认", MergedStageEnum.CODE_GEN_REVIEW),
    /** 卡点⑥：代码评审 approve 认领（阶段⑤尾段，进入阶段⑥前）。 */
    CODE_REVIEW_APPROVE("CODE_REVIEW_APPROVE", "代码评审 approve 认领", MergedStageEnum.CODE_GEN_REVIEW),
    TEST_REPORT("TEST_REPORT", "测试报告确认", MergedStageEnum.TEST_REPORT);

    private final String code;
    private final String label;
    private final MergedStageEnum stage;

    StageCardType(String code, String label, MergedStageEnum stage) {
        this.code = code;
        this.label = label;
        this.stage = stage;
    }

    public String getCode() {
        return code;
    }

    public String getLabel() {
        return label;
    }

    /** 落点阶段（8 阶段主干）。 */
    public MergedStageEnum getStage() {
        return stage;
    }

    /** 按 cardType 字符串解析（缺省回退 {@code null}，兼容既有字符串常量）。 */
    public static StageCardType of(String code) {
        if (code == null) {
            return null;
        }
        for (StageCardType t : values()) {
            if (t.code.equalsIgnoreCase(code.trim())) {
                return t;
            }
        }
        return null;
    }
}
