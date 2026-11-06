package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.CodeGenConcurrencyConfig;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.config.RepoRetrievalConfig;
import com.bank.aird.dto.codegen.CodegenConfigUpdateRequest;
import com.bank.aird.dto.codegen.CodegenConfigVO;
import com.bank.aird.enums.EmbeddingMode;
import com.bank.aird.enums.IdentityPath;
import com.bank.aird.service.AuditLogService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Map;

/**
 * 代码生成系统配置读写服务（对齐 07 §9.7 接口 44）。
 *
 * <p>统一汇聚 T01~T04 已落地的配置键：最大并发数、GitLab 连接（url/token/mock）、embedding 开关、
 * 检索模式（{@code app.repo.retrieval.mode}）、提交身份路径（{@code app.codegen.identity-path}）、
 * 多仓库策略（{@code app.codegen.multi-repo-strategy}）、回退节点（{@code app.codegen.reject-rollback-node}）、
 * 重试次数上限（按阶段默认 3）。</p>
 *
 * <p><b>敏感项</b>：GitLab token / webhook secret <b>不明文回显</b>（掩码返回）；写入时空值表示保持原值。</p>
 *
 * <p><b>落盘说明</b>：配置以 {@code application.yml} / 环境变量为基线，本服务对 {@code @Configuration}
 * 数据对象做<b>进程内运行时覆盖</b>（不落库、不新增表）；重启后回到基线值。已生效的覆盖项：
 * 最大并发数、GitLab 连接、embedding 开关、检索模式、提交身份路径、多仓库策略、回退节点——
 * 均被运行期服务（并发控制/同步/协调器）实时读取。{@code lock-store} 属启动期锁定项，运行时仅提示、需重启生效。</p>
 */
@Service
public class CodeGenConfigService {

    private static final Logger log = LoggerFactory.getLogger(CodeGenConfigService.class);

    private final GitLabConfig gitLabConfig;
    private final RepoRetrievalConfig repoRetrievalConfig;
    private final CodeGenConcurrencyConfig codeGenConcurrencyConfig;
    private final AuditLogService auditLogService;

    /** 重试次数上限（按阶段可配，默认 3；#22=C）。 */
    @Value("${app.codegen.retry-default:3}")
    private int retryDefault = 3;

    /** 分布式锁后端（启动期锁定，运行时修改需重启）。 */
    @Value("${app.codegen.lock-store:memory}")
    private String lockStore = "memory";

    /** 打回回退节点（默认按缺陷类型自动判定；#8=C）。 */
    @Value("${app.codegen.reject-rollback-node:AUTO_BY_DEFECT}")
    private String rejectRollbackNode = "AUTO_BY_DEFECT";

    public CodeGenConfigService(GitLabConfig gitLabConfig,
                                RepoRetrievalConfig repoRetrievalConfig,
                                CodeGenConcurrencyConfig codeGenConcurrencyConfig,
                                AuditLogService auditLogService) {
        this.gitLabConfig = gitLabConfig;
        this.repoRetrievalConfig = repoRetrievalConfig;
        this.codeGenConcurrencyConfig = codeGenConcurrencyConfig;
        this.auditLogService = auditLogService;
    }

    /** 读取当前配置（敏感项掩码）。 */
    public CodegenConfigVO get() {
        CodegenConfigVO.GitlabConfigVO gitlab = new CodegenConfigVO.GitlabConfigVO(
                gitLabConfig.isEnabled(),
                gitLabConfig.isMock(),
                gitLabConfig.getEndpoint(),
                mask(gitLabConfig.getToken()),
                mask(gitLabConfig.getWebhookSecret()),
                gitLabConfig.getDefaultBranch(),
                gitLabConfig.getTimeoutSeconds());
        return new CodegenConfigVO(
                codeGenConcurrencyConfig.getMaxConcurrency(),
                codeGenConcurrencyConfig.getQueueCapacity(),
                codeGenConcurrencyConfig.getLockTtlSeconds(),
                lockStore,
                gitlab,
                repoRetrievalConfig.isEmbeddingEnabled(),
                repoRetrievalConfig.getMode(),
                repoRetrievalConfig.getStrategy() == null ? null : repoRetrievalConfig.getStrategy().name(),
                codeGenConcurrencyConfig.getIdentityPath() == null ? null : codeGenConcurrencyConfig.getIdentityPath().name(),
                codeGenConcurrencyConfig.isAllowServiceAccountImpersonation(),
                codeGenConcurrencyConfig.getServiceAccountAuthorizationRef(),
                codeGenConcurrencyConfig.isClaimRequireAllRepos(),
                codeGenConcurrencyConfig.getMultiRepoSubmitStrategy(),
                rejectRollbackNode,
                retryDefault);
    }

    /**
     * 更新配置（仅覆盖请求中非空字段）。
     *
     * <p>无操作人上下文（直接调用/内部用途）；敏感开关（服务账号代提交）的审计由
     * {@link #update(CodegenConfigUpdateRequest, Long, String)} 承载 —— 本重载以 {@code SYSTEM} 留痕。</p>
     *
     * @return 更新后的配置（敏感项掩码）
     */
    public CodegenConfigVO update(CodegenConfigUpdateRequest req) {
        return update(req, null, "SYSTEM");
    }

    /**
     * 更新配置（带操作人上下文，供控制器调用；用于敏感开关的审计留痕）。
     *
     * @param req       更新请求（null 项不改）
     * @param actorId   操作人 id（可空）
     * @param actorName 操作人名称（可空）
     * @return 更新后的配置（敏感项掩码）
     */
    public CodegenConfigVO update(CodegenConfigUpdateRequest req, Long actorId, String actorName) {
        if (req == null) {
            throw new BusinessException(400, "请求体不能为空");
        }
        // 并发控制
        if (req.maxConcurrency() != null) {
            if (req.maxConcurrency() < 1) {
                throw new BusinessException(400, "最大并发数必须 ≥ 1");
            }
            codeGenConcurrencyConfig.setMaxConcurrency(req.maxConcurrency());
        }
        if (req.queueCapacity() != null) {
            codeGenConcurrencyConfig.setQueueCapacity(req.queueCapacity());
        }
        if (req.lockTtlSeconds() != null) {
            codeGenConcurrencyConfig.setLockTtlSeconds(req.lockTtlSeconds());
        }
        if (req.lockStore() != null && !req.lockStore().isBlank()) {
            // 启动期锁定项：运行时仅记录提示，实际切换需重启
            log.warn("app.codegen.lock-store 为启动期配置，运行时修改 [{} → {}] 需重启生效",
                    lockStore, req.lockStore());
        }
        // 提交身份路径
        if (req.identityPath() != null && !req.identityPath().isBlank()) {
            codeGenConcurrencyConfig.setIdentityPath(parseIdentityPath(req.identityPath()));
        }
        // 【P1-3】服务账号代提交开关（60-3 敏感项）：开启须特例授权信息 + 审计留痕（含前后值），默认保持 false。
        if (req.allowServiceAccountImpersonation() != null) {
            boolean before = codeGenConcurrencyConfig.isAllowServiceAccountImpersonation();
            boolean after = req.allowServiceAccountImpersonation();
            if (after) {
                String ref = req.authorizationRef() == null ? "" : req.authorizationRef().trim();
                if (ref.isEmpty()) {
                    throw new BusinessException(400,
                            "开启服务账号代提交（60-3）须提供特例授权信息：authorizationRef"
                                    + "（授权人/授权时间/授权范围），并强制留审计；默认禁止。");
                }
                codeGenConcurrencyConfig.setServiceAccountAuthorizationRef(ref);
            } else {
                // 关闭 → 清空特例授权留痕（fail-closed 回默认）
                codeGenConcurrencyConfig.setServiceAccountAuthorizationRef("");
            }
            codeGenConcurrencyConfig.setAllowServiceAccountImpersonation(after);
            if (before != after || after) {
                auditLogService.log(null, actorId, actorName, "CODEGEN_CONFIG_SENSITIVE_UPDATE",
                        String.valueOf(before), String.valueOf(after),
                        Map.of("key", "allow-service-account-impersonation",
                                "before", before, "after", after,
                                "authorizationRef", after
                                        ? codeGenConcurrencyConfig.getServiceAccountAuthorizationRef() : ""));
            }
        }
        if (req.claimRequireAllRepos() != null) {
            codeGenConcurrencyConfig.setClaimRequireAllRepos(req.claimRequireAllRepos());
        }
        // 多仓库策略（#34=C）
        if (req.multiRepoStrategy() != null && !req.multiRepoStrategy().isBlank()) {
            codeGenConcurrencyConfig.setMultiRepoSubmitStrategy(normalizeStrategy(req.multiRepoStrategy()));
        }
        // 回退节点（#8=C）
        if (req.rejectRollbackNode() != null && !req.rejectRollbackNode().isBlank()) {
            this.rejectRollbackNode = req.rejectRollbackNode().trim().toUpperCase(Locale.ROOT);
        }
        if (req.retryDefault() != null) {
            if (req.retryDefault() < 0) {
                throw new BusinessException(400, "重试次数上限不能为负");
            }
            this.retryDefault = req.retryDefault();
        }
        // 检索 / embedding
        if (req.embeddingEnabled() != null) {
            repoRetrievalConfig.setEmbeddingEnabled(req.embeddingEnabled());
        }
        if (req.retrievalMode() != null && !req.retrievalMode().isBlank()) {
            repoRetrievalConfig.setMode(req.retrievalMode().trim().toLowerCase(Locale.ROOT));
        }
        if (req.retrievalStrategy() != null && !req.retrievalStrategy().isBlank()) {
            repoRetrievalConfig.setStrategy(parseEmbeddingMode(req.retrievalStrategy()));
        }
        // GitLab 连接
        if (req.gitlab() != null) {
            applyGitlab(req.gitlab());
        }
        return get();
    }

    private void applyGitlab(CodegenConfigUpdateRequest.GitlabUpdate g) {
        if (g.enabled() != null) {
            gitLabConfig.setEnabled(g.enabled());
        }
        if (g.mock() != null) {
            gitLabConfig.setMock(g.mock());
        }
        if (g.endpoint() != null) {
            gitLabConfig.setEndpoint(g.endpoint().trim());
        }
        if (g.defaultBranch() != null && !g.defaultBranch().isBlank()) {
            gitLabConfig.setDefaultBranch(g.defaultBranch().trim());
        }
        if (g.timeoutSeconds() != null && g.timeoutSeconds() > 0) {
            gitLabConfig.setTimeoutSeconds(g.timeoutSeconds());
        }
        // 敏感项：仅当传入明文（非空）时覆盖，避免掩码串回写
        if (g.token() != null && !g.token().isBlank()) {
            gitLabConfig.setToken(g.token().trim());
        }
        if (g.webhookSecret() != null && !g.webhookSecret().isBlank()) {
            gitLabConfig.setWebhookSecret(g.webhookSecret().trim());
        }
    }

    private IdentityPath parseIdentityPath(String raw) {
        String v = raw.trim().toUpperCase(Locale.ROOT);
        try {
            return IdentityPath.valueOf(v);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(400, "非法提交身份路径: " + raw
                    + "（合法值：AUTO_PATH_A/FORCE_B/FORCE_C）");
        }
    }

    private EmbeddingMode parseEmbeddingMode(String raw) {
        String v = raw.trim().toUpperCase(Locale.ROOT);
        try {
            return EmbeddingMode.valueOf(v);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(400, "非法检索策略: " + raw + "（合法值：KEYWORD/VECTOR）");
        }
    }

    private String normalizeStrategy(String raw) {
        String v = raw.trim().toUpperCase(Locale.ROOT);
        return CrossRepoCoordinator.INDEPENDENT.equals(v)
                ? CrossRepoCoordinator.INDEPENDENT : CrossRepoCoordinator.STRICT;
    }

    /**
     * 敏感串掩码：未配置 → 空串；已配置 → {@code ****} + 末 4 位（长度不足 4 时仅 {@code ****}）。
     */
    static String mask(String secret) {
        if (secret == null || secret.isBlank()) {
            return "";
        }
        String s = secret.trim();
        if (s.length() <= 4) {
            return "****";
        }
        return "****" + s.substring(s.length() - 4);
    }
}
