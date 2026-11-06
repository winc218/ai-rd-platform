package com.bank.aird.enums;

/**
 * 特性级 12 阶段：提测状态。
 *
 * <p>{@link #SUBMIT_TEST_REJECTED} 为 ⑫ 提测退回态：可直接再次提测
 * （{@code PhaseGateService} 仅在 {@code SUBMITTED} 时拒绝重复提测）。</p>
 */
public enum SubmitTestStatus {
    NOT_SUBMITTED("待提测"),
    SUBMITTED("已提测"),
    SUBMIT_TEST_REJECTED("提测退回");

    private final String label;

    SubmitTestStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
