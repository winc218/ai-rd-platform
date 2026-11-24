package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.CredentialConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 加密密钥的解析与 fail-closed。
 *
 * <p><b>本类的核心断言只有一条：没有密钥就抛错，任何 profile 都一样。</b>
 * 平台<b>不带任何内置密钥</b>——这一条比"用哪个密钥"重要得多：内置密钥会让真实 PAT
 * 被一个写在仓库里的字符串加密，而所有健康检查都显示正常。</p>
 *
 * <p>纯单元测试：{@link MockEnvironment} 模拟 profile，{@link CredentialConfig} 有字段默认值与 setter。</p>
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

    // ---------- 判据：没有密钥 → 拒绝（且不许悄悄用内置密钥） ----------

    @Test
    @DisplayName("没配密钥 → 任何 profile 都抛错，消息指向 CREDENTIAL_AES_KEY_REF")
    void noKeyFailsClosedInEveryProfile() {
        for (String[] profiles : new String[][]{{}, {"dev"}, {"test"}, {"local"}, {"prod"}}) {
            LocalAesKeyProvider provider = new LocalAesKeyProvider(config("", ""), env(profiles));
            BusinessException e = assertThrows(BusinessException.class, provider::aesKey,
                    "profile=" + String.join(",", profiles) + " 没配密钥却拿到了密钥——说明还有内置兜底");
            assertNotNull(e.getMessage());
            assertTrue(e.getMessage().contains("CREDENTIAL_AES_KEY_REF"),
                    "错误信息必须写清去配哪个环境变量：" + e.getMessage());
            assertTrue(e.getMessage().contains("fail-closed"), e.getMessage());
        }
    }

    // ---------- 密钥来源 ----------

    @Test
    @DisplayName("没有密钥、也没有 dev/test profile → 同样拒绝（不再有 profile 分支兜底）")
    void productionLikeProfileWithoutKeyFailsClosed() {
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config("", ""), env("prod"));
        BusinessException e = assertThrows(BusinessException.class, provider::aesKey);
        assertTrue(e.getMessage().contains("CREDENTIAL_AES_KEY_REF"), e.getMessage());
    }

    @Test
    @DisplayName("aes-key-ref 直接给出密钥 → 使用它（生产唯一来源）")
    void externalKeyIsUsed() {
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config(VALID_KEY_B64, ""), env("prod"));
        assertArrayEquals(Base64.getDecoder().decode(VALID_KEY_B64), provider.aesKey());
    }

    @Test
    @DisplayName("dev/test 可用配置内的 default-aes-key")
    void devProfileMayUseConfiguredDefaultKey() {
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config("", VALID_KEY_B64), env("dev"));
        assertArrayEquals(Base64.getDecoder().decode(VALID_KEY_B64), provider.aesKey());
    }

    @Test
    @DisplayName("生产用配置内的 default-aes-key → 拒绝（必须走环境变量）")
    void prodRejectsConfiguredDefaultKey() {
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config("", VALID_KEY_B64), env("prod"));
        BusinessException e = assertThrows(BusinessException.class, provider::aesKey);
        assertTrue(e.getMessage().contains("CREDENTIAL_AES_KEY_REF"), e.getMessage());
    }

    @Test
    @DisplayName("外部密钥优先于 default-aes-key")
    void externalKeyTakesPrecedenceOverDefault() {
        String another = Base64.getEncoder().encodeToString(
                "abcdefghijklmnopqrstuvwxyz012345".getBytes(StandardCharsets.UTF_8));
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config(another, VALID_KEY_B64), env("dev"));
        assertArrayEquals(Base64.getDecoder().decode(another), provider.aesKey());
    }

    // ---------- 长度校验（不静默补零） ----------

    @Test
    @DisplayName("长度不足（非 16/24/32）→ 直接拒绝，不静默补零")
    void shortKeyRejectedNotZeroPadded() {
        String weak = Base64.getEncoder().encodeToString(
                "ai-rd-platform-dev-key-001".getBytes(StandardCharsets.UTF_8));
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config(weak, ""), env("dev"));
        BusinessException e = assertThrows(BusinessException.class, provider::aesKey,
                "长度不足的密钥必须直接拒绝，不得静默补零");
        assertTrue(e.getMessage().contains("长度非法"), e.getMessage());
    }

    @Test
    @DisplayName("明文短密钥（非 Base64、不足 32 字节）→ 拒绝")
    void shortPlaintextKeyRejected() {
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config("short-secret", ""), env("test"));
        assertThrows(BusinessException.class, provider::aesKey);
    }
}
