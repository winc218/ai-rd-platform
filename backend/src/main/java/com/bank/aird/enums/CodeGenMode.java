package com.bank.aird.enums;

/**
 * 代码生成双模式（对齐 07 §2.3）。用户二选一。
 */
public enum CodeGenMode {
    PLATFORM("模式A 平台自动"),
    LOCAL("模式B 本地 Agent");

    private final String label;

    CodeGenMode(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
