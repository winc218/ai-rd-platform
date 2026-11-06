package com.bank.aird.enums;

/**
 * 个人 Git 凭据类型（对齐 07 §15.2.9）。
 */
public enum GitCredentialType {
    PAT("个人访问令牌"),
    OAUTH("OAuth 令牌");

    private final String label;

    GitCredentialType(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
