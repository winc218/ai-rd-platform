package com.bank.aird.enums;

/**
 * 特性级 13 阶段：UAT 状态。
 *
 * <p>{@link #UAT_REJECTED} 为 ⑬ UAT 退回态：不改 {@code submitTestStatus}，
 * 因此可直接再次标记 UAT 完成（{@code PhaseGateService} 无需改动）。</p>
 */
public enum UatStatus {
    NOT_DONE("待 UAT"),
    DONE("UAT完成"),
    UAT_REJECTED("UAT 不通过");

    private final String label;

    UatStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
