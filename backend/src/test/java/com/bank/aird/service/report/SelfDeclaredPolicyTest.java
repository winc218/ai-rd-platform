package com.bank.aird.service.report;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 自证策略的解析：只有明确 {@code BLOCK} 才收紧，其余一律回落 {@code ACCEPT}。
 *
 * <p>为什么单列这几条：这个值来自部署环境（{@code REPORT_SELF_DECLARED_POLICY}）。
 * 拼错时最坏的后果不是「值写错」，而是<b>静默按 ACCEPT 跑</b>——运维以为收紧了、实际没有。
 * 所以这里既钉「识别哪些值」，也钉「不可识别时回落到什么」，让回落行为是<b>被写下来的决定</b>
 * 而不是某个 {@code equalsIgnoreCase} 的副作用。</p>
 */
class SelfDeclaredPolicyTest {

    @Test
    void 只有明确BLOCK才收紧() {
        assertTrue(SelfDeclaredPolicy.blocked("BLOCK"));
        assertTrue(SelfDeclaredPolicy.blocked(" block "), "忽略大小写与空白，否则 `block` 会被当成没配");
        assertFalse(SelfDeclaredPolicy.blocked("ACCEPT"));
        assertFalse(SelfDeclaredPolicy.blocked(null), "没配 = 保持现网行为");
        assertFalse(SelfDeclaredPolicy.blocked(""), "空值 = 保持现网行为");
    }

    @Test
    void 不可识别的值回落ACCEPT() {
        // 拼错（少一个字母）是最容易发生的一种：必须回落而不是判死所有报告
        assertEquals(SelfDeclaredPolicy.ACCEPT, SelfDeclaredPolicy.effective("BLOK"));
        assertEquals(SelfDeclaredPolicy.ACCEPT, SelfDeclaredPolicy.effective("true"));
        assertEquals(SelfDeclaredPolicy.ACCEPT, SelfDeclaredPolicy.effective(null));
        assertFalse(SelfDeclaredPolicy.recognized("BLOK"), "回落要能被上报（调用方据此告警）");
    }

    @Test
    void 可识别的值原样生效() {
        assertEquals(SelfDeclaredPolicy.BLOCK, SelfDeclaredPolicy.effective("BLOCK"));
        assertEquals(SelfDeclaredPolicy.BLOCK, SelfDeclaredPolicy.effective("block"));
        assertEquals(SelfDeclaredPolicy.ACCEPT, SelfDeclaredPolicy.effective("ACCEPT"));
        assertTrue(SelfDeclaredPolicy.recognized("ACCEPT"));
    }

    /** 配置键是运维唯一的抓手，拼错就查不到——把它钉住。 */
    @Test
    void 配置键与文档一致() {
        assertEquals("app.report.self-declared-policy", SelfDeclaredPolicy.KEY);
    }
}
