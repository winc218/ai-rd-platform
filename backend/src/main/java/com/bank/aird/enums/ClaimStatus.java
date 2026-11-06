package com.bank.aird.enums;

/**
 * 认领状态（对齐 07 §15.3）。approve 后正式归属牵头人。
 */
public enum ClaimStatus {
    WAIT_APPROVE("待 approve"),
    CLAIMED("已认领"),
    CLAIM_EXCEPTION("认领异常"),
    TERMINATED("已终止");

    private final String label;

    ClaimStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
