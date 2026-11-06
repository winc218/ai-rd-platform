package com.bank.aird.enums;

/**
 * 需求计划状态。
 */
public enum PlanStatus {
    IN_PROGRESS("进行中"),
    COMPLETED("已完成");

    private final String label;

    PlanStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
