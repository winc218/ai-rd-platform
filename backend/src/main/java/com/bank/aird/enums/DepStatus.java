package com.bank.aird.enums;

/**
 * 跨仓库变更依赖状态（对齐 07 §2.2.6）。
 */
public enum DepStatus {
    PENDING("待同步"),
    SYNCED("已同步"),
    IGNORED("已忽略");

    private final String label;

    DepStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
