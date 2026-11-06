package com.bank.aird.enums;

/**
 * 档案草稿状态（对齐 07 §2.2.3）。
 */
public enum DraftStatus {
    PENDING("待确认"),
    CONFIRMED("已确认"),
    REJECTED("已拒绝");

    private final String label;

    DraftStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
