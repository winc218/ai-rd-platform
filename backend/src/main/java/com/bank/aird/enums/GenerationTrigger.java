package com.bank.aird.enums;

/**
 * 生成任务触发来源（{@code generation_task.trigger_type}）。
 */
public enum GenerationTrigger {
    /** 卡点确认后的正常推进（③ 确认 → ④ 生成 等）。 */
    AUTO_ADVANCE("自动推进"),
    /** 打回后按意见重新生成（③/④ 的 REGENERATE）。 */
    REJECT_REGENERATE("打回重生成"),
    /** 打回后退回 ⑤ 重跑（⑧ 的 RETEST_ALL / RETEST_STORY，以及 ⑫⑬ 的 BACK_TO_SPEC_GEN）。 */
    REJECT_RETEST("打回重测"),
    /** 失败后人工重试。 */
    MANUAL_RETRY("人工重试");

    private final String label;

    GenerationTrigger(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
