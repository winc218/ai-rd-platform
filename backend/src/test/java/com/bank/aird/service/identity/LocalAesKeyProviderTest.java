package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.CredentialConfig;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * LocalAesKeyProvider 安全测试（对齐 QA 安全加固 P1 / P2-1）。
 *
 * <p>覆盖：① dev/test 用默认/兜底密钥 → 可用（WARN）；② 非 dev/test 且未配置外部密钥 → fail-closed 抛异常；
 * ③ 已通过环境变量引用提供合法密钥 → 正常；④ 短/非法长度密钥 → 直接拒绝（不静默补零）。</p>
 *
 * <p>纯单元测试：以 {@link MockEnvironment} 模拟 profile，{@link CredentialConfig} 具备字段默认值与 setter。</p>
 */
class LocalAesKeyProviderTest {

    /** 一个合法的 32 字节 AES-256 密钥（Base64）。 */
    private static final String VALID_KEY_B64 =
            Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));

    private MockEnvironment env(String... activeProfiles) {
        MockEnvironment e = new MockEnvironment();
        if (activeProfiles != null && activeProfiles.length > 0) {
            e.setActiveProfiles(activeProfiles);
        }
        return e;
    }

    private CredentialConfig config(String aesKeyRef, String defaultAesKey) {
        CredentialConfig c = new CredentialConfig();
        c.setAesKeyRef(aesKeyRef == null ? "" : aesKeyRef);
        c.setDefaultAesKey(defaultAesKey == null ? "" : defaultAesKey);
        return c;
    }

    // ① dev/test profile 未配置任何密钥 → 使用内置开发兜底密钥，可用
    @Test
    void devProfileUsesBuiltinFallbackKey() {
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config("", ""), env("dev"));
        byte[] key = provider.aesKey();
        assertNotNull(key);
        assertEquals(32, key.length, "dev 兜底密钥为 32 字节（AES-256）");
        assertArrayEquals(LocalAesKeyProvider.DEV_FALLBACK_KEY.getBytes(StandardCharsets.UTF_8), key);
        assertEquals("LOCAL", provider.mode());
    }

    // ①(变体) test profile + default-aes-key 已配置 → 可用
    @Test
    void testProfileUsesConfiguredDefaultKey() {
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config("", VALID_KEY_B64), env("test"));
        assertEquals(32, provider.aesKey().length, "test 允许 default-aes-key");
    }

    // ② 非 dev/test + 未配置任何密钥 → fail-closed
    @Test
    void prodWithoutAnyKeyFailsClosed() {
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config("", ""), env("prod"));
        BusinessException e = assertThrows(BusinessException.class, provider::aesKey,
                "生产未配置密钥 → 必须阻断（fail-closed）");
        assertNotNull(e.getMessage());
        org.junit.jupiter.api.Assertions.assertTrue(e.getMessage().contains("AES_KEY_REF"),
                "错误信息须明确提示 AES_KEY_REF 环境变量");
    }

    // ②(变体) 无激活 profile（未显式声明 dev/test）→ 视为生产，fail-closed
    @Test
    void noActiveProfileTreatedAsProductionAndFailsClosed() {
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config("", ""), env());
        assertThrows(BusinessException.class, provider::aesKey,
                "无 profile 视为生产 → 未配置密钥必须阻断");
    }

    // ②(变体) 非 dev/test + 仅配置 default-aes-key（占位来源）→ fail-closed（生产须走环境变量）
    @Test
    void prodWithOnlyDefaultKeyFailsClosed() {
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config("", VALID_KEY_B64), env("prod"));
        BusinessException e = assertThrows(BusinessException.class, provider::aesKey,
                "生产仅用 default-aes-key 占位 → 必须阻断");
        org.junit.jupiter.api.Assertions.assertTrue(e.getMessage().contains("AES_KEY_REF"));
    }

    // ③ 已通过环境变量引用提供合法密钥 → 正常（生产亦可）
    @Test
    void prodWithExternalKeyProvidedSucceeds() {
        // aes-key-ref 直接给出 Base64 密钥本身（getenv 返回 null 时按 ref 取值）
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config(VALID_KEY_B64, ""), env("prod"));
        byte[] key = provider.aesKey();
        assertArrayEquals(Base64.getDecoder().decode(VALID_KEY_B64), key, "使用环境变量引用提供的密钥");
    }

    // ③(变体) dev/test 下外部密钥优先于 default-aes-key
    @Test
    void externalKeyTakesPrecedenceOverDefault() {
        String another = Base64.getEncoder().encodeToString(
                "abcdefghijklmnopqrstuvwxyz012345".getBytes(StandardCharsets.UTF_8));
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config(another, VALID_KEY_B64), env("dev"));
        assertArrayEquals(Base64.getDecoder().decode(another), provider.aesKey());
    }

    // ④ P2-1：长度不足（非 16/24/32）→ 直接拒绝，不静默补零
    @Test
    void shortKeyRejectedNotZeroPadded() {
        // "ai-rd-platform-dev-key-001"（26 字节，即原公开弱占位）→ 非法长度，拒绝
        String weak = Base64.getEncoder().encodeToString(
                "ai-rd-platform-dev-key-001".getBytes(StandardCharsets.UTF_8));
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config(weak, ""), env("dev"));
        BusinessException e = assertThrows(BusinessException.class, provider::aesKey,
                "长度不足的密钥必须直接拒绝，不得静默补零");
        org.junit.jupiter.api.Assertions.assertTrue(e.getMessage().contains("长度非法"));
    }

    // ④(变体) 明文短密钥（非 Base64、不足 32 字节）→ 拒绝
    @Test
    void shortPlaintextKeyRejected() {
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config("short-secret", ""), env("test"));
        assertThrows(BusinessException.class, provider::aesKey);
    }
}
