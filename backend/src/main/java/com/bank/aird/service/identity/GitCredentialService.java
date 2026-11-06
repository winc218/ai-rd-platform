package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.CredentialConfig;
import com.bank.aird.entity.UserGitCredential;
import com.bank.aird.enums.GitCredentialStatus;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.repository.UserGitCredentialRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.GitLabSyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 个人 Git 凭据托管服务（路径A 核心，对齐 07 §16.3.6 / §21.6 / PRD §4L.5）。
 *
 * <p><b>进得来（自助绑定）、存得安（AES-256-GCM）、看得见（指纹脱敏）、失效得住（状态 + 阻断）</b>：
 * 绑定即加密（密文落库、明文不落库不落日志）；列表/详情仅返回 {@code secretFingerprint} 等脱敏字段；
 * 解绑置 {@code REVOKED}；校验更新 {@code status}/{@code lastVerifiedAt}；<b>任何接口不返回明文</b>。</p>
 */
@Service
public class GitCredentialService {

    private static final Logger log = LoggerFactory.getLogger(GitCredentialService.class);

    /** 默认最小权限 scope（只读仓库 + push）。 */
    public static final String DEFAULT_SCOPE = "read_repository,write_repository";

    /** 必须包含的最小权限（push）。 */
    private static final String REQUIRED_SCOPE = "write_repository";

    /** 禁止的高危 scope（权限最小化，禁止管理员/删仓库等）。 */
    private static final List<String> FORBIDDEN_SCOPES =
            List.of("api_admin", "sudo", "admin", "delete_repository", "delete_repo", "delete_user");

    private final UserGitCredentialRepository credentialRepository;
    private final CredentialCryptoService cryptoService;
    private final GitLabSyncService gitLabSyncService;
    private final AuditLogService auditLogService;
    private final CredentialConfig credentialConfig;
    private final IdGenerator idGenerator;

    public GitCredentialService(UserGitCredentialRepository credentialRepository,
                                CredentialCryptoService cryptoService,
                                GitLabSyncService gitLabSyncService,
                                AuditLogService auditLogService,
                                CredentialConfig credentialConfig,
                                IdGenerator idGenerator) {
        this.credentialRepository = credentialRepository;
        this.cryptoService = cryptoService;
        this.gitLabSyncService = gitLabSyncService;
        this.auditLogService = auditLogService;
        this.credentialConfig = credentialConfig;
        this.idGenerator = idGenerator;
    }

    /**
     * 自助绑定/重绑个人凭据（PAT/OAuth）：立即加密落库，返回脱敏实体。
     *
     * @param userId   归属人（=牵头人）
     * @param repoId   按仓库绑定（可空 = 默认凭据）
     * @param type     凭据类型
     * @param secret   明文凭据（<b>仅入参，不落库不落日志</b>）
     * @param scope    最小权限 scope（可空 → 默认 {@link #DEFAULT_SCOPE}）
     * @param expiresAt 过期时间（可空）
     */
    @Transactional
    public UserGitCredential bind(Long userId, Long repoId, GitCredentialType type, String secret,
                                  String scope, Instant expiresAt) {
        if (userId == null) {
            throw new BusinessException(400, "凭据归属人不能为空");
        }
        if (secret == null || secret.isBlank()) {
            throw new BusinessException(400, "凭据明文不能为空");
        }
        GitCredentialType credType = type == null ? GitCredentialType.PAT : type;
        String normalizedScope = normalizeScope(scope);
        assertScopeMinimal(normalizedScope);

        // 库中密文 + 指纹；明文不落库
        String encrypted = cryptoService.encrypt(secret);
        String fingerprint = cryptoService.fingerprint(secret);

        UserGitCredential row = credentialRepository.findByUserId(userId).stream()
                .filter(c -> Objects.equals(c.getRepoId(), repoId))
                .filter(c -> c.getCredentialType() == credType)
                .findFirst()
                .orElse(null);
        boolean created = false;
        if (row == null) {
            row = new UserGitCredential();
            row.setId(idGenerator.nextId());
            row.setUserId(userId);
            row.setRepoId(repoId);
            row.setCredentialType(credType);
            created = true;
        }
        row.setEncryptedSecret(encrypted);
        row.setSecretFingerprint(fingerprint);
        row.setScope(normalizedScope);
        row.setExpiresAt(expiresAt);
        row.setStatus(GitCredentialStatus.ACTIVE);
        row.setBoundAt(Instant.now());
        row.setRevokedAt(null);
        credentialRepository.save(row);

        auditLogService.log(null, userId, "SYSTEM", created ? "GIT_CREDENTIAL_BIND" : "GIT_CREDENTIAL_REBIND",
                null, null, Map.of("credentialId", row.getId(), "repoId", repoId == null ? "*" : repoId,
                        "credentialType", credType.name(), "fingerprint", fingerprint, "scope", normalizedScope));
        return row;
    }

    /** 我的凭据列表（脱敏视图由 DTO 层处理；<b>不返回明文</b>）。 */
    public List<UserGitCredential> listByUser(Long userId) {
        return credentialRepository.findByUserId(userId);
    }

    /**
     * 校验凭据有效性（调 GitLab {@code GET /user}）：更新 {@code status}/{@code lastVerifiedAt}。
     *
     * @return 校验后的凭据（脱敏）
     */
    @Transactional
    public UserGitCredential verify(Long userId, Long credentialId) {
        UserGitCredential row = getOwnedOrThrow(userId, credentialId);
        if (row.getStatus() == GitCredentialStatus.REVOKED) {
            throw BusinessException.conflict("凭据已撤销，无法校验");
        }
        if (isExpired(row)) {
            row.setStatus(GitCredentialStatus.EXPIRED);
            row.setLastVerifiedAt(Instant.now());
            credentialRepository.save(row);
            auditLogService.log(null, userId, "SYSTEM", "GIT_CREDENTIAL_VERIFY",
                    null, null, Map.of("credentialId", row.getId(), "status", "EXPIRED",
                            "fingerprint", row.getSecretFingerprint()));
            return row;
        }
        boolean valid = gitLabSyncService.verifyUserCredential(decrypt(row));
        row.setStatus(valid ? GitCredentialStatus.ACTIVE : GitCredentialStatus.INVALID);
        row.setLastVerifiedAt(Instant.now());
        credentialRepository.save(row);
        auditLogService.log(null, userId, "SYSTEM", "GIT_CREDENTIAL_VERIFY",
                null, null, Map.of("credentialId", row.getId(), "status", row.getStatus().name(),
                        "fingerprint", row.getSecretFingerprint()));
        return row;
    }

    /** 解绑/撤销（置 {@code REVOKED} + {@code revokedAt}；写审计）。 */
    @Transactional
    public void revoke(Long userId, Long credentialId) {
        UserGitCredential row = getOwnedOrThrow(userId, credentialId);
        row.setStatus(GitCredentialStatus.REVOKED);
        row.setRevokedAt(Instant.now());
        credentialRepository.save(row);
        auditLogService.log(null, userId, "SYSTEM", "GIT_CREDENTIAL_REVOKE",
                null, null, Map.of("credentialId", row.getId(),
                        "fingerprint", row.getSecretFingerprint()));
    }

    /**
     * 取用于 push 的凭据（路径A）：内存解密，<b>用后须 {@link PushCredential#clearSecret()}</b>。
     *
     * <p>选择顺序：按仓库绑定优先 → 默认凭据；状态非 {@code ACTIVE} 或已过期 → 返回 {@code null}。</p>
     */
    public PushCredential decryptForUse(Long userId, Long repoId) {
        if (userId == null) {
            return null;
        }
        List<UserGitCredential> candidates = candidates(userId, repoId);
        for (UserGitCredential c : candidates) {
            if (c.getStatus() != GitCredentialStatus.ACTIVE) {
                continue;
            }
            if (isExpired(c)) {
                markExpired(c);
                continue;
            }
            return new PushCredential(null, decrypt(c));
        }
        return null;
    }

    /** 是否存在可用于 push 的有效凭据。 */
    public boolean hasValidCredential(Long userId, Long repoId) {
        PushCredential cred = decryptForUse(userId, repoId);
        if (cred == null) {
            return false;
        }
        cred.clearSecret();
        return true;
    }

    /** 指纹脱敏展示。 */
    public String maskedFingerprint(UserGitCredential c) {
        return cryptoService.maskedFingerprint(c == null ? null : c.getSecretFingerprint());
    }

    // ---------- 内部 ----------

    private List<UserGitCredential> candidates(Long userId, Long repoId) {
        List<UserGitCredential> all = credentialRepository.findByUserId(userId);
        List<UserGitCredential> repoScoped = new ArrayList<>();
        List<UserGitCredential> defaults = new ArrayList<>();
        for (UserGitCredential c : all) {
            if (repoId != null && Objects.equals(c.getRepoId(), repoId)) {
                repoScoped.add(c);
            } else if (c.getRepoId() == null) {
                defaults.add(c);
            }
        }
        // 仓库级优先；其次默认；PAT 优先于 OAUTH
        repoScoped.sort(this::preferPat);
        defaults.sort(this::preferPat);
        List<UserGitCredential> ordered = new ArrayList<>(repoScoped);
        ordered.addAll(defaults);
        return ordered;
    }

    private int preferPat(UserGitCredential a, UserGitCredential b) {
        return Integer.compare(a.getCredentialType() == GitCredentialType.PAT ? 0 : 1,
                b.getCredentialType() == GitCredentialType.PAT ? 0 : 1);
    }

    private String decrypt(UserGitCredential c) {
        return cryptoService.decrypt(c.getEncryptedSecret());
    }

    private boolean isExpired(UserGitCredential c) {
        return c.getExpiresAt() != null && c.getExpiresAt().isBefore(Instant.now());
    }

    private void markExpired(UserGitCredential c) {
        c.setStatus(GitCredentialStatus.EXPIRED);
        credentialRepository.save(c);
        log.info("凭据已过期（credentialId={}，fingerprint={}）", c.getId(), c.getSecretFingerprint());
    }

    private UserGitCredential getOwnedOrThrow(Long userId, Long credentialId) {
        UserGitCredential row = credentialRepository.findById(credentialId)
                .orElseThrow(() -> BusinessException.notFound("凭据不存在: " + credentialId));
        if (!Objects.equals(row.getUserId(), userId)) {
            throw BusinessException.forbidden("无权访问他人凭据");
        }
        return row;
    }

    private String normalizeScope(String scope) {
        if (scope == null || scope.isBlank()) {
            return DEFAULT_SCOPE;
        }
        List<String> items = new ArrayList<>();
        for (String s : scope.split(",")) {
            String v = s.trim().toLowerCase(Locale.ROOT);
            if (!v.isEmpty()) {
                items.add(v);
            }
        }
        return String.join(",", items);
    }

    private void assertScopeMinimal(String scope) {
        List<String> items = List.of(scope.split(","));
        for (String forbidden : FORBIDDEN_SCOPES) {
            if (items.contains(forbidden)) {
                throw new BusinessException(400,
                        "凭据 scope 超出最小权限（禁止 " + forbidden + "），仅允许 read_repository,write_repository");
            }
        }
        if (!items.contains(REQUIRED_SCOPE)) {
            throw new BusinessException(400,
                    "凭据 scope 必须包含 " + REQUIRED_SCOPE + "（push 权限），当前：" + scope);
        }
    }

    /** 便于展示的到期预警阈值（天）。 */
    public int expiryWarnDays() {
        return credentialConfig.getExpiryWarnDays();
    }
}
