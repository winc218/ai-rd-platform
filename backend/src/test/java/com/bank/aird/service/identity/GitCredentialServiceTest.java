package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserGitCredential;
import com.bank.aird.enums.GitCredentialStatus;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.repository.UserGitCredentialRepository;
import com.bank.aird.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GitCredentialService：加密存储（断言库中非明文）、指纹脱敏、解绑置 REVOKED、校验更新 status/lastVerifiedAt、
 * scope 最小权限、过期处理。
 */
@SpringBootTest
@Transactional
class GitCredentialServiceTest {

    private static final String SECRET = "glpat-SECRET-1234567890";

    @Autowired
    private GitCredentialService gitCredentialService;
    @Autowired
    private UserGitCredentialRepository credentialRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private CredentialCryptoService cryptoService;
    @Autowired
    private IdGenerator idGenerator;

    private Long user() {
        User u = new User();
        u.setId(idGenerator.nextId());
        u.setUsername("cred-" + idGenerator.nextId());
        u.setPasswordHash("x");
        u.setName("凭据人");
        u.setRole("DEVELOPER");
        u.setActive(true);
        u.setCreatedAt(Instant.now());
        u.setUpdatedAt(Instant.now());
        return userRepository.save(u).getId();
    }

    @Test
    void bindStoresCiphertextNotPlaintext() {
        Long userId = user();
        UserGitCredential bound = gitCredentialService.bind(userId, null, GitCredentialType.PAT, SECRET,
                null, null);

        UserGitCredential reloaded = credentialRepository.findById(bound.getId()).orElseThrow();
        assertNotEquals(SECRET, reloaded.getEncryptedSecret(), "库中不得为明文");
        assertFalse(reloaded.getEncryptedSecret().contains(SECRET), "密文不得包含明文片段");
        assertTrue(reloaded.getEncryptedSecret().startsWith("v1:"), "AES-GCM 密文带版本前缀");
        // 可正确解密还原（仅内部使用）
        assertEquals(SECRET, cryptoService.decrypt(reloaded.getEncryptedSecret()));
        // 指纹：SHA-256 前 8 位，脱敏展示 ****xxxx
        assertNotNull(reloaded.getSecretFingerprint());
        assertEquals(8, reloaded.getSecretFingerprint().length());
        assertEquals("****" + reloaded.getSecretFingerprint().substring(4),
                cryptoService.maskedFingerprint(reloaded.getSecretFingerprint()));
        assertEquals(GitCredentialStatus.ACTIVE, reloaded.getStatus());
        assertNotNull(reloaded.getBoundAt());
        // 默认最小权限 scope
        assertEquals(GitCredentialService.DEFAULT_SCOPE, reloaded.getScope());
    }

    @Test
    void decryptForUseReturnsSecretAndCanBeCleared() {
        Long userId = user();
        gitCredentialService.bind(userId, null, GitCredentialType.PAT, SECRET, null, null);
        PushCredential cred = gitCredentialService.decryptForUse(userId, null);
        assertNotNull(cred);
        assertEquals(SECRET, cred.secret());
        cred.clearSecret();
        assertFalse(cred.hasSecret(), "用后即清");
    }

    @Test
    void revokeSetsRevoked() {
        Long userId = user();
        UserGitCredential bound = gitCredentialService.bind(userId, null, GitCredentialType.PAT, SECRET,
                null, null);
        gitCredentialService.revoke(userId, bound.getId());
        UserGitCredential reloaded = credentialRepository.findById(bound.getId()).orElseThrow();
        assertEquals(GitCredentialStatus.REVOKED, reloaded.getStatus());
        assertNotNull(reloaded.getRevokedAt());
        assertFalse(gitCredentialService.hasValidCredential(userId, null), "撤销后不再可用");
    }

    @Test
    void verifyUpdatesStatusAndLastVerifiedAt() {
        Long userId = user();
        UserGitCredential bound = gitCredentialService.bind(userId, null, GitCredentialType.PAT, SECRET,
                null, null);
        assertNull(bound.getLastVerifiedAt());
        UserGitCredential verified = gitCredentialService.verify(userId, bound.getId());
        assertEquals(GitCredentialStatus.ACTIVE, verified.getStatus());
        assertNotNull(verified.getLastVerifiedAt(), "校验更新 lastVerifiedAt");
    }

    @Test
    void scopeMinimalEnforced() {
        Long userId = user();
        assertThrows(BusinessException.class, () -> gitCredentialService.bind(userId, null,
                GitCredentialType.PAT, SECRET, "read_repository", null), "缺少 write_repository 拒绝绑定");
        assertThrows(BusinessException.class, () -> gitCredentialService.bind(userId, null,
                GitCredentialType.PAT, SECRET, "write_repository,sudo", null), "高危 scope 拒绝绑定");
    }

    @Test
    void expiredCredentialNotUsable() {
        Long userId = user();
        gitCredentialService.bind(userId, null, GitCredentialType.PAT, SECRET, null,
                Instant.now().minusSeconds(60));
        assertFalse(gitCredentialService.hasValidCredential(userId, null), "过期凭据不可用");
    }

    @Test
    void bindBlankSecretRejected() {
        Long userId = user();
        assertThrows(BusinessException.class,
                () -> gitCredentialService.bind(userId, null, GitCredentialType.PAT, "  ", null, null));
    }
}
