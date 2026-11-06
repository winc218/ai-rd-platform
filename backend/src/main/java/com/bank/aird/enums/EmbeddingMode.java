package com.bank.aird.enums;

/**
 * 检索模式（可插拔，对齐 07 §2.2.4 / §6.5）。#36：内网无 embedding，默认降级 KEYWORD。
 */
public enum EmbeddingMode {
    VECTOR("向量"),
    KEYWORD("关键词");

    private final String label;

    EmbeddingMode(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
