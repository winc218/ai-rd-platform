package com.bank.aird.enums;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 三档判定：>=80 开发就绪 / 60~79 可研发介入 / <60 暂不建议。
 */
class DecisionEnumTest {

    @Test
    void score80AndAboveIsReady() {
        assertEquals(DecisionEnum.READY, DecisionEnum.fromScore(new BigDecimal("80")));
        assertEquals(DecisionEnum.READY, DecisionEnum.fromScore(new BigDecimal("97.5")));
    }

    @Test
    void score60To79IsConditional() {
        assertEquals(DecisionEnum.CONDITIONAL, DecisionEnum.fromScore(new BigDecimal("60")));
        assertEquals(DecisionEnum.CONDITIONAL, DecisionEnum.fromScore(new BigDecimal("79.99")));
    }

    @Test
    void scoreBelow60IsNotReady() {
        assertEquals(DecisionEnum.NOT_READY, DecisionEnum.fromScore(new BigDecimal("59.99")));
        assertEquals(DecisionEnum.NOT_READY, DecisionEnum.fromScore(new BigDecimal("0")));
        assertEquals(DecisionEnum.NOT_READY, DecisionEnum.fromScore(null));
    }
}
