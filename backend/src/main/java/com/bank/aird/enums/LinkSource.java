package com.bank.aird.enums;

/**
 * 需求/故事 ↔ 仓库关联来源（对齐 07 §2.2.5）。
 */
public enum LinkSource {
    AI("AI 推测"),
    MANUAL("人工指定");

    private final String label;

    LinkSource(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
