package com.bank.aird.enums;

/**
 * 迭代状态。
 */
public enum SprintStatus {
    NOT_STARTED("未开始"),
    IN_PROGRESS("进行中"),
    CLOSED("已结束");

    private final String label;

    SprintStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
