package com.bank.aird.service.evidence;

import com.bank.aird.enums.EvidenceLevel;
import com.bank.aird.enums.MergedStageEnum;

/**
 * 阶段 × 需要哪些事实 × 本平台可达上限（设计 §3.4 那张表落成代码）。
 *
 * <p><b>为什么把"每阶段看哪些事实"抽成一张表</b>：判定器必须是纯函数，它不能自己去判断
 * 「这个阶段该不该看回查记录」。若把这类条件写进判定分支，加一个阶段就要改判定器，
 * 而判定器一改，所有阶段的结论都可能跟着动。抽成表之后，加阶段只加一行。</p>
 *
 * <p><b>可达上限是本平台的能力，不是这个阶段的重要性</b>：①②③④ 只能到 E1（产物没有可校验锚点），
 * ⑤ 只能到 E2（没有报告），⑥⑦ 到 E2（E3 需树对账通道），⑧ 取 ⑥⑦ 的最低档。</p>
 */
public enum StageEvidenceSpec {

    /** ① 需求评审：评审正文 + 人工确认留痕，无 commit/报告锚点。 */
    REQUIREMENT_REVIEW(MergedStageEnum.REQUIREMENT_REVIEW, EvidenceLevel.E1, false, false, false),

    /** ② 需规生成：需规文档，无锚点。 */
    SPEC_GENERATE(MergedStageEnum.SPEC_GENERATE, EvidenceLevel.E1, false, false, false),

    /** ③ 需规评审：需规文档 + 预评审意见，无锚点。 */
    SPEC_REVIEW(MergedStageEnum.SPEC_REVIEW, EvidenceLevel.E1, false, false, false),

    /** ④ 特性故事生成：故事 + AC，无锚点。 */
    FEATURE_STORY(MergedStageEnum.FEATURE_STORY, EvidenceLevel.E1, false, false, false),

    /** ⑤ 代码生成+评审：回查记录（分支/commit/变更文件数/作者），<b>没有报告</b> → 上限 E2。 */
    CODE_GEN_REVIEW(MergedStageEnum.CODE_GEN_REVIEW, EvidenceLevel.E2, true, false, false),

    /** ⑥ 单测生成+验证：⑤ 的事实 + 该阶段报告。<b>上传通道的上限就是 E2</b>（见设计 §3.5.1）。 */
    UNIT_TEST_VERIFY(MergedStageEnum.UNIT_TEST_VERIFY, EvidenceLevel.E2, true, true, false),

    /** ⑦ 接口案例生成+测试：同 ⑥（接口覆盖率本期无采集通道，不参与判定）。 */
    API_CASE_TEST(MergedStageEnum.API_CASE_TEST, EvidenceLevel.E2, true, true, false),

    /** ⑧ 测试报告生成：不产生新证据，等级取 ⑥⑦ 的最低档。 */
    TEST_REPORT(MergedStageEnum.TEST_REPORT, EvidenceLevel.E2, false, false, true);

    private final MergedStageEnum stage;
    private final EvidenceLevel releaseCap;
    private final boolean usesVerifyFacts;
    private final boolean usesReportFacts;
    private final boolean derivedFromDependencies;

    StageEvidenceSpec(MergedStageEnum stage, EvidenceLevel releaseCap, boolean usesVerifyFacts,
                      boolean usesReportFacts, boolean derivedFromDependencies) {
        this.stage = stage;
        this.releaseCap = releaseCap;
        this.usesVerifyFacts = usesVerifyFacts;
        this.usesReportFacts = usesReportFacts;
        this.derivedFromDependencies = derivedFromDependencies;
    }

    public MergedStageEnum getStage() {
        return stage;
    }

    /**
     * 本平台当前能力下该阶段的可达上限。
     *
     * <p><b>注意这不是判定结果</b>：实际等级永远 ≤ 本值。它只用于解释「为什么不是上一档」时
     * 判断"已是可达上限"。</p>
     */
    public EvidenceLevel getReleaseCap() {
        return releaseCap;
    }

    /** 该阶段是否使用 ⑤ 的回查事实。 */
    public boolean usesVerifyFacts() {
        return usesVerifyFacts;
    }

    /** 该阶段是否使用报告接收事实（⑥⑦）。 */
    public boolean usesReportFacts() {
        return usesReportFacts;
    }

    /** 该阶段是否由下游评估派生（⑧）。 */
    public boolean isDerivedFromDependencies() {
        return derivedFromDependencies;
    }

    /**
     * 按阶段取规格。
     *
     * @param stage 阶段
     * @return 规格（不认识的阶段直接抛，不静默兜底成 E0——那会把"没实现"说成"没证据"）
     */
    public static StageEvidenceSpec of(MergedStageEnum stage) {
        for (StageEvidenceSpec spec : values()) {
            if (spec.stage == stage) {
                return spec;
            }
        }
        throw new IllegalArgumentException("没有为阶段 " + stage + " 定义证据规格");
    }
}
