package com.bank.aird.enums;

/**
 * 仓库记忆增量变更来源（对齐 07 §2.2.4）。
 */
public enum ChangeSource {
    WEBHOOK("Webhook"),
    SCHEDULED("定时"),
    MANUAL("手动");

    private final String label;

    ChangeSource(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
