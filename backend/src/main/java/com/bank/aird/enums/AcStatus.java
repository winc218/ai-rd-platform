package com.bank.aird.enums;

/**
 * AC（验收条件）澄清状态：仅两态（v4.0 取消「已验证达标」）。
 * 验收确认是独立字段（acceptedBy/acceptedAt），不产生第三种状态。
 */
public enum AcStatus {
    NOT_CLARIFIED("未澄清"),
    CLARIFIED("已澄清");

    private final String label;

    AcStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
