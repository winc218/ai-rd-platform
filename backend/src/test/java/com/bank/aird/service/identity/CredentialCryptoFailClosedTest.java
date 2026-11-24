package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.CredentialConfig;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.repository.UserGitCredentialRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.GitLabSyncService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * <b>没有密钥时，凭据加解密与"保存凭据"必须失败</b>，而不是退回某个默认密钥。
 *
 * <p><b>为什么这条值得单独一个测试类</b>：这是本仓最容易"看起来一切正常"的缺陷——
 * 一旦代码里留了内置兜底密钥，用户照常绑 PAT、照常看到"绑定成功"，而那个 PAT 是被一个
 * 写在仓库里的字符串加密的。没有任何报错、没有任何告警，直到有人把仓库翻出来。</p>
 *
 * <p>同时钉住既有行为没变：同一个密钥可逆、密文带 {@code v1:} 前缀（在别处存的密文不能被读坏）。</p>
 */
class CredentialCryptoFailClosedTest {

    private static final String VALID_KEY_B64 =
            Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));

    /** 一个"什么都没配"的环境（密钥引用与配置内密钥都为空）。 */
    private CredentialCryptoService cryptoWithoutKey() {
        CredentialConfig config = new CredentialConfig();
        config.setAesKeyRef("");
        config.setDefaultAesKey("");
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config, new MockEnvironment());
        return new CredentialCryptoService(provider);
    }

    private CredentialCryptoService cryptoWithKey() {
        CredentialConfig config = new CredentialConfig();
        config.setAesKeyRef(VALID_KEY_B64);
        config.setDefaultAesKey("");
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config, new MockEnvironment());
        return new CredentialCryptoService(provider);
    }

    // ---------- 判据②：没配密钥 → 明确报错 ----------

    @Test
    @DisplayName("② 没配密钥 → 加密抛错，消息指向 CREDENTIAL_AES_KEY_REF（不返回密文）")
    void encryptFailsWithoutKey() {
        CredentialCryptoService crypto = cryptoWithoutKey();

        BusinessException e = assertThrows(BusinessException.class, () -> crypto.encrypt("ghp_secret"));

        assertTrue(e.getMessage().contains("CREDENTIAL_AES_KEY_REF"), e.getMessage());
        assertTrue(e.getMessage().contains("fail-closed"), e.getMessage());
    }

    @Test
    @DisplayName("② 没配密钥 → 解密也抛错（库里有密文、密钥丢了，不能把密文当明文返回）")
    void decryptFailsWithoutKey() {
        // 真实场景：密文是**有密钥时**写进去的，后来密钥没了
        String cipher = cryptoWithKey().encrypt("ghp_secret");

        BusinessException e = assertThrows(BusinessException.class, () -> cryptoWithoutKey().decrypt(cipher));

        assertTrue(e.getMessage().contains("CREDENTIAL_AES_KEY_REF"), e.getMessage());
    }

    @Test
    @DisplayName("密文被截断/损坏 → 明确报「密文格式非法」，不是把数组越界抛到界面上")
    void corruptedCipherIsReportedAsCorrupted() {
        CredentialCryptoService crypto = cryptoWithKey();

        BusinessException e = assertThrows(BusinessException.class, () -> crypto.decrypt("v1:AAAA"));

        assertTrue(e.getMessage().contains("密文格式非法"), e.getMessage());
    }

    @Test
    @DisplayName("② 没配密钥 → 保存 Git 凭据直接失败，且**一行都不落库**（不是静默存明文）")
    void bindFailsWithoutKeyAndSavesNothing() {
        UserGitCredentialRepository repository = mock(UserGitCredentialRepository.class);
        GitCredentialService service = new GitCredentialService(
                repository,
                cryptoWithoutKey(),
                mock(GitLabSyncService.class),
                mock(AuditLogService.class),
                new CredentialConfig(),
                new IdGenerator());

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.bind(1L, null, GitCredentialType.PAT, "ghp_secret", null, null));

        assertTrue(e.getMessage().contains("CREDENTIAL_AES_KEY_REF"), e.getMessage());
        verify(repository, never()).save(any());
        verify(repository, never()).saveAndFlush(any());
        assertFalse(e.getMessage().contains("ghp_secret"), "错误信息里不许出现明文凭据");
    }

    // ---------- 判据③：有密钥时行为不变 ----------

    @Test
    @DisplayName("③ 同一个密钥可逆，密文形如 v1: 前缀（既有密文不能被读坏）")
    void roundTripKeepsFormat() {
        CredentialCryptoService crypto = cryptoWithKey();

        String cipher = crypto.encrypt("ghp_secret");

        assertTrue(cipher.startsWith("v1:"), "密文格式是既有约定（v1: 前缀）: " + cipher);
        assertFalse(cipher.contains("ghp_secret"), "密文里不许出现明文");
        assertTrue(crypto.decrypt(cipher).equals("ghp_secret"), "同一个密钥必须可逆");
        assertFalse(crypto.encrypt("ghp_secret").equals(cipher), "IV 随机：两次加密不该得到同一串");
    }

    @Test
    @DisplayName("③ 密钥是从环境变量引用解析出来的（不是硬编码），换密钥后旧密文解不开")
    void differentKeyCannotDecryptOldCipher() {
        String other = Base64.getEncoder().encodeToString(
                "fedcba9876543210fedcba9876543210".getBytes(StandardCharsets.UTF_8));
        String cipher = cryptoWithKey().encrypt("ghp_secret");

        CredentialConfig config = new CredentialConfig();
        config.setAesKeyRef(other);
        LocalAesKeyProvider provider = new LocalAesKeyProvider(config, new MockEnvironment());
        CredentialCryptoService otherCrypto = new CredentialCryptoService(provider);

        assertThrows(RuntimeException.class, () -> otherCrypto.decrypt(cipher),
                "换密钥后必须解不开（GCM 认证失败），而不是悄悄返回乱码");
    }
}
