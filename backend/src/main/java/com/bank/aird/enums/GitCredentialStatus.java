package com.bank.aird.enums;

/**
 * 个人 Git 凭据状态（对齐 07 §15.2.9）。
 */
public enum GitCredentialStatus {
    ACTIVE("有效"),
    INVALID("无效"),
    EXPIRED("已过期"),
    REVOKED("已撤销");

    private final String label;

    GitCredentialStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
