package com.bank.aird.enums;

import java.math.BigDecimal;

/**
 * AI 评审三档结论：>=80 开发就绪（绿标） / 60~79 可研发介入 / <60 暂不建议。
 */
public enum DecisionEnum {
    READY("开发就绪"),
    CONDITIONAL("可研发介入"),
    NOT_READY("暂不建议");

    private final String label;

    DecisionEnum(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    /** 按总分判定三档结论（客户口径：80/60 分档）。 */
    public static DecisionEnum fromScore(BigDecimal score) {
        if (score == null) {
            return NOT_READY;
        }
        if (score.compareTo(new BigDecimal("80")) >= 0) {
            return READY;
        }
        if (score.compareTo(new BigDecimal("60")) >= 0) {
            return CONDITIONAL;
        }
        return NOT_READY;
    }
}
