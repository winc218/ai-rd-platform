package com.bank.aird.enums;

/**
 * 仓库类型（对齐 07 §2.2.1）。
 */
public enum RepoType {
    BACKEND("后端"),
    FRONTEND("前端"),
    BATCH("批量"),
    OTHER("其他");

    private final String label;

    RepoType(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
