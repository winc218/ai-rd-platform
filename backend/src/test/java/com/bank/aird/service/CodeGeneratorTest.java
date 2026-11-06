package com.bank.aird.service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 编号生成：REQ-{planCode}-{seq} / F-{reqCode}-{seq} / US-{reqCode}-{seq}，3 位补零自增。
 */
@SpringBootTest
@Transactional
class CodeGeneratorTest {

    @Autowired
    private CodeGenerator codeGenerator;

    @Test
    void requirementCodeFormatAndIncrement() {
        String c1 = codeGenerator.nextRequirementCode("PLANTEST01");
        String c2 = codeGenerator.nextRequirementCode("PLANTEST01");
        assertTrue(c1.matches("REQ-PLANTEST01-\\d{3}"));
        assertTrue(c2.matches("REQ-PLANTEST01-\\d{3}"));
        int seq1 = Integer.parseInt(c1.substring(c1.length() - 3));
        int seq2 = Integer.parseInt(c2.substring(c2.length() - 3));
        assertEquals(seq1 + 1, seq2);
    }

    @Test
    void featureAndStoryCodeChainRequirementCode() {
        String reqCode = "REQ-PLANTEST02-001";
        String f = codeGenerator.nextFeatureCode(reqCode);
        String us = codeGenerator.nextStoryCode(reqCode);
        assertTrue(f.startsWith("F-" + reqCode + "-"));
        assertTrue(us.startsWith("US-" + reqCode + "-"));
        assertTrue(f.matches("F-REQ-PLANTEST02-001-\\d{3}"));
        assertTrue(us.matches("US-REQ-PLANTEST02-001-\\d{3}"));
    }

    @Test
    void sequencesAreIndependentPerScope() {
        String a1 = codeGenerator.nextRequirementCode("SCOPE_A");
        String b1 = codeGenerator.nextRequirementCode("SCOPE_B");
        // 不同计划编号各自从 001 起
        assertEquals("REQ-SCOPE_A-001", a1);
        assertEquals("REQ-SCOPE_B-001", b1);
    }
}
