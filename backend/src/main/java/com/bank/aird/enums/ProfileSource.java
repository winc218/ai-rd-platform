package com.bank.aird.enums;

/**
 * 仓库档案来源（对齐 07 §2.2.3）。
 */
public enum ProfileSource {
    AI_DRAFTED("AI 草拟"),
    MANUAL("人工");

    private final String label;

    ProfileSource(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
