package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.config.CodeGenConcurrencyConfig;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.config.RepoRetrievalConfig;
import com.bank.aird.dto.codegen.CodegenConfigUpdateRequest;
import com.bank.aird.dto.codegen.CodegenConfigVO;
import com.bank.aird.entity.CodegenConfig;
import com.bank.aird.enums.EmbeddingMode;
import com.bank.aird.enums.IdentityPath;
import com.bank.aird.repository.CodegenConfigRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.identity.CredentialCryptoService;
import com.fasterxml.jackson.core.type.TypeReference;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 代码生成系统配置读写服务（对齐 07 §9.7 接口 44）。
 *
 * <p>统一汇聚 T01~T04 已落地的配置键：最大并发数、GitLab 连接（url/token/mock）、embedding 开关、
 * 检索模式（{@code app.repo.retrieval.mode}）、提交身份路径（{@code app.codegen.identity-path}）、
 * 多仓库策略（{@code app.codegen.multi-repo-strategy}）、回退节点（{@code app.codegen.reject-rollback-node}）、
 * 重试次数上限（按阶段默认 3）。</p>
 *
 * <p><b>敏感项</b>：GitLab token / webhook secret <b>不明文回显</b>（掩码返回）；写入时空值表示保持原值；
 * 落库时加密（{@code v1:} AES-256-GCM，复用 {@link CredentialCryptoService}），
 * <b>库里不出现明文</b>。</p>
 *
 * <p><b>落盘与优先级（v1.3 起）</b>：配置落在单行表 {@code codegen_config}（JSON 列）。
 * 优先级：<b>库里的值覆盖 {@code application.yml}</b>——后者是「默认值」，界面上的保存才是「当前配置」。
 * 启动时读一次（{@link #loadPersisted()}），{@link #update} 成功后立即写库，所以
 * 「界面改完 → 重启 → 配置还在」这条链路成立；{@link #resetPersisted} 删掉该行即回落默认。</p>
 *
 * <p><b>为什么之前会有「改完重启就没了」</b>：本服务原来只对 {@code @Configuration} 数据对象做
 * 进程内覆盖，没有任何 save。界面能改、却留不住，是最坏的一种「看起来配置过了」——
 * 用户当晚因此把一次 mock 数据当真数据用。</p>
 *
 * <p><b>读不出来怎么办</b>：<b>不启动失败</b>——打 {@code log.error} 并回落到 {@code application.yml}，
 * 同时把 {@code configLoadedFromDb=false} 返回给界面，让「本次运行用的是默认配置」看得见。
 * 静默回落正是这类事故的成因：配置项显示得像配置好了，实际是默认值。</p>
 *
 * <p><b>例外：{@code lock-store} 不落库</b>。它是启动期锁定项（改了要重启才生效），
 * 落库会让「保存一次配置」在下次启动时悄悄换掉锁实现（memory→redis），
 * 这不该由界面决定，所以只认 {@code application.yml}。</p>
 */
@Service
public class CodeGenConfigService {

    private static final Logger log = LoggerFactory.getLogger(CodeGenConfigService.class);

    /** 单行表固定主键。 */
    private static final int SINGLETON_ID = 1;

    /** JSON 结构版本（用于将来迁移；当前固定 1）。 */
    private static final int SCHEMA_VERSION = 1;

    private final GitLabConfig gitLabConfig;
    private final RepoRetrievalConfig repoRetrievalConfig;
    private final CodeGenConcurrencyConfig codeGenConcurrencyConfig;
    private final AuditLogService auditLogService;
    private final CodegenConfigRepository codegenConfigRepository;
    private final CredentialCryptoService cryptoService;

    /** 重试次数上限（按阶段可配，默认 3；#22=C）。 */
    @Value("${app.codegen.retry-default:3}")
    private int retryDefault = 3;

    /** 分布式锁后端（启动期锁定，运行时修改需重启；<b>不落库</b>，见类注释）。 */
    @Value("${app.codegen.lock-store:memory}")
    private String lockStore = "memory";

    /** 打回回退节点（默认按缺陷类型自动判定；#8=C）。 */
    @Value("${app.codegen.reject-rollback-node:AUTO_BY_DEFECT}")
    private String rejectRollbackNode = "AUTO_BY_DEFECT";

    /** 本次运行是否成功从库中读到配置（false = 用的是 application.yml 默认值）。 */
    private volatile boolean configLoadedFromDb = false;

    /**
     * {@code application.yml} 基线快照（在叠加库值<b>之前</b>拍下）。
     *
     * <p>用途只有一个：「恢复默认」需要真的回到 yml 的值，而 {@code @Value} 字段读过一次就没了，
     * 没有基线就只能「删行 + 重启」，那等于要求用户重启应用才能撤销一次误配。</p>
     *
     * <p>含明文密钥（内存态），与 {@code GitLabConfig} 自己持有明文是同一风险级别，不额外落盘。</p>
     */
    private ConfigSnapshot baseline;

    public CodeGenConfigService(GitLabConfig gitLabConfig,
                                RepoRetrievalConfig repoRetrievalConfig,
                                CodeGenConcurrencyConfig codeGenConcurrencyConfig,
                                AuditLogService auditLogService,
                                CodegenConfigRepository codegenConfigRepository,
                                CredentialCryptoService cryptoService) {
        this.gitLabConfig = gitLabConfig;
        this.repoRetrievalConfig = repoRetrievalConfig;
        this.codeGenConcurrencyConfig = codeGenConcurrencyConfig;
        this.auditLogService = auditLogService;
        this.codegenConfigRepository = codegenConfigRepository;
        this.cryptoService = cryptoService;
    }

    /**
     * 启动时装载已落库的配置（覆盖 {@code application.yml} 的值）。
     *
     * <p>顺序很重要：<b>先拍基线，再叠加库值</b>——反过来会把库值当成基线，
     * 「恢复默认」就变成「恢复到上次保存的值」。</p>
     */
    @PostConstruct
    public void loadPersisted() {
        baseline = snapshot();
        reloadFromPersisted();
    }

    /**
     * 从库中重新载入配置（覆盖内存字段）。
     *
     * <p>任何读取失败（行损坏、JSON 非法、密文解不开）都<b>不抛异常</b>：
     * 打 {@code log.error}，把 {@link #configLoadedFromDb} 置 false，保留当前内存值
     * （即 {@code application.yml} 默认）。启动不能因为一行坏数据而失败——
     * 那会把「配置读不出来」升级成「服务起不来」。</p>
     */
    public void reloadFromPersisted() {
        try {
            Optional<CodegenConfig> row = codegenConfigRepository.findById(SINGLETON_ID);
            if (row.isEmpty()) {
                configLoadedFromDb = false;
                log.info("codegen_config 无已保存行：本次运行使用 application.yml 默认值");
                return;
            }
            ConfigSnapshot loaded = fromPersistedJson(row.get().getConfigJson());
            apply(loaded);
            configLoadedFromDb = true;
            log.info("已从 codegen_config 载入代码生成配置（updatedAt={}, updatedBy={}）",
                    row.get().getUpdatedAt(), row.get().getUpdatedBy());
        } catch (Exception e) {
            configLoadedFromDb = false;
            log.error("读取已保存的代码生成配置失败，本次运行回落到 application.yml 默认值"
                    + "（界面会显示 configLoadedFromDb=false）：{}", e.getMessage(), e);
        }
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
                retryDefault,
                configLoadedFromDb);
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
     * <p>内存生效 → 立即写库。写库失败会抛 500 并明说「已在本次运行生效，但重启后会回默认」——
     * 不吞掉，因为吞掉的后果正是这次要修的毛病（用户以为存住了）。</p>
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
            // 启动期锁定项：运行时仅记录提示，实际切换需重启；不落库（见类注释）
            log.warn("app.codegen.lock-store 为启动期配置，运行时修改 [{} → {}] 需重启生效（不落库）",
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
                // stageFrom/stageTo 只放阶段枚举名或 null：这是一个布尔开关的前后值，不是阶段流转，
                // 传进去会让审计表出现 stage_from=true 这种读不懂的账（且这两列是 VARCHAR(32) 的阶段名语义）。
                auditLogService.log(null, actorId, actorName, "CODEGEN_CONFIG_SENSITIVE_UPDATE",
                        null, null,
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
        persist(actorId);
        return get();
    }

    /**
     * 删除落库配置并回落 {@code application.yml} 默认值（「恢复默认」入口）。
     *
     * <p>没有这个入口，一旦录错值就无法自证：界面显示的仍是那个错值，而库里那行也没人能看。
     * 删除后内存立即回到基线（不是「下次启动才生效」），否则用户会以为没生效又点一次。</p>
     *
     * @param actorId   操作人 id（可空）
     * @param actorName 操作人名称（可空）
     */
    @Transactional
    public void resetPersisted(Long actorId, String actorName) {
        codegenConfigRepository.findById(SINGLETON_ID).ifPresent(codegenConfigRepository::delete);
        if (baseline != null) {
            apply(baseline);
        }
        configLoadedFromDb = false;
        auditLogService.log(null, actorId, actorName, "CODEGEN_CONFIG_RESET_PERSISTED", null, null,
                Map.of("scope", "codegen_config", "fallback", "application.yml"));
        log.warn("已删除 codegen_config 落库配置并回落到 application.yml 默认值（操作人={}）", actorId);
    }

    // ---------- 内部：落库 ----------

    /** 把当前内存配置写入单行表（敏感项加密；失败即抛，绝不存明文）。 */
    private void persist(Long actorId) {
        String json;
        try {
            json = toPersistedJson(snapshot());
        } catch (RuntimeException e) {
            // 加密失败（如生产未配置 AES 密钥）→ 拒绝写库。明文落库比「存不住」严重得多。
            // 「本次已生效、重启会回默认」这句必须留着：它区分了「改了没生效」与「生效了但存不下」，
            // 两者对运维的动作完全不同（前者重试保存，后者先修加密配置再说）。
            throw new BusinessException(500, "代码生成配置本次已生效、重启会回默认：敏感项加密失败，未写库"
                    + "（" + e.getMessage() + "）。请检查凭据加密配置"
                    + "（CREDENTIAL_AES_KEY_REF / app.credential.aes-key-ref）后再保存一次。");
        }
        try {
            CodegenConfig row = codegenConfigRepository.findById(SINGLETON_ID).orElseGet(CodegenConfig::new);
            row.setId(SINGLETON_ID);
            row.setConfigJson(json);
            row.setUpdatedAt(Instant.now());
            row.setUpdatedBy(actorId);
            codegenConfigRepository.save(row);
            configLoadedFromDb = true;
        } catch (RuntimeException e) {
            log.error("代码生成配置落库失败：{}", e.getMessage(), e);
            throw new BusinessException(500, "代码生成配置本次已生效、重启会回默认：写库失败"
                    + "（" + e.getMessage() + "）。请检查数据库可用性后重试保存。");
        }
    }

    /** 内存 → 快照（含明文密钥，仅内存态）。 */
    private ConfigSnapshot snapshot() {
        return new ConfigSnapshot(
                codeGenConcurrencyConfig.getMaxConcurrency(),
                codeGenConcurrencyConfig.getQueueCapacity(),
                codeGenConcurrencyConfig.getLockTtlSeconds(),
                gitLabConfig.isEnabled(),
                gitLabConfig.isMock(),
                gitLabConfig.getEndpoint(),
                gitLabConfig.getToken(),
                gitLabConfig.getWebhookSecret(),
                gitLabConfig.getDefaultBranch(),
                gitLabConfig.getTimeoutSeconds(),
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

    /** 快照 → 内存（只覆盖快照里非 null 的项；null 表示「库里没存这个字段」，保持当前值）。 */
    private void apply(ConfigSnapshot s) {
        if (s == null) {
            return;
        }
        if (s.maxConcurrency() != null) {
            codeGenConcurrencyConfig.setMaxConcurrency(s.maxConcurrency());
        }
        if (s.queueCapacity() != null) {
            codeGenConcurrencyConfig.setQueueCapacity(s.queueCapacity());
        }
        if (s.lockTtlSeconds() != null) {
            codeGenConcurrencyConfig.setLockTtlSeconds(s.lockTtlSeconds());
        }
        if (s.gitlabEnabled() != null) {
            gitLabConfig.setEnabled(s.gitlabEnabled());
        }
        if (s.gitlabMock() != null) {
            gitLabConfig.setMock(s.gitlabMock());
        }
        if (s.gitlabEndpoint() != null) {
            gitLabConfig.setEndpoint(s.gitlabEndpoint());
        }
        if (s.gitlabToken() != null) {
            gitLabConfig.setToken(s.gitlabToken());
        }
        if (s.gitlabWebhookSecret() != null) {
            gitLabConfig.setWebhookSecret(s.gitlabWebhookSecret());
        }
        if (s.gitlabDefaultBranch() != null) {
            gitLabConfig.setDefaultBranch(s.gitlabDefaultBranch());
        }
        if (s.gitlabTimeoutSeconds() != null && s.gitlabTimeoutSeconds() > 0) {
            gitLabConfig.setTimeoutSeconds(s.gitlabTimeoutSeconds());
        }
        if (s.embeddingEnabled() != null) {
            repoRetrievalConfig.setEmbeddingEnabled(s.embeddingEnabled());
        }
        if (s.retrievalMode() != null) {
            repoRetrievalConfig.setMode(s.retrievalMode());
        }
        if (s.retrievalStrategy() != null) {
            repoRetrievalConfig.setStrategy(parseEmbeddingMode(s.retrievalStrategy()));
        }
        if (s.identityPath() != null) {
            codeGenConcurrencyConfig.setIdentityPath(parseIdentityPath(s.identityPath()));
        }
        if (s.allowServiceAccountImpersonation() != null) {
            codeGenConcurrencyConfig.setAllowServiceAccountImpersonation(s.allowServiceAccountImpersonation());
        }
        if (s.serviceAccountAuthorizationRef() != null) {
            codeGenConcurrencyConfig.setServiceAccountAuthorizationRef(s.serviceAccountAuthorizationRef());
        }
        if (s.claimRequireAllRepos() != null) {
            codeGenConcurrencyConfig.setClaimRequireAllRepos(s.claimRequireAllRepos());
        }
        if (s.multiRepoStrategy() != null) {
            codeGenConcurrencyConfig.setMultiRepoSubmitStrategy(normalizeStrategy(s.multiRepoStrategy()));
        }
        if (s.rejectRollbackNode() != null) {
            this.rejectRollbackNode = s.rejectRollbackNode();
        }
        if (s.retryDefault() != null) {
            this.retryDefault = s.retryDefault();
        }
        // lockStore 不参与（启动期锁定项，只认 application.yml）
    }

    /** 快照 → 落库 JSON（token / webhookSecret 加密；字段名固定，便于将来迁移）。 */
    String toPersistedJson(ConfigSnapshot s) {
        Map<String, Object> gitlab = new LinkedHashMap<>();
        gitlab.put("enabled", s.gitlabEnabled());
        gitlab.put("mock", s.gitlabMock());
        gitlab.put("endpoint", s.gitlabEndpoint());
        gitlab.put("defaultBranch", s.gitlabDefaultBranch());
        gitlab.put("timeoutSeconds", s.gitlabTimeoutSeconds());
        gitlab.put("tokenEnc", encryptSecret(s.gitlabToken()));
        gitlab.put("webhookSecretEnc", encryptSecret(s.gitlabWebhookSecret()));

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schemaVersion", SCHEMA_VERSION);
        root.put("maxConcurrency", s.maxConcurrency());
        root.put("queueCapacity", s.queueCapacity());
        root.put("lockTtlSeconds", s.lockTtlSeconds());
        root.put("gitlab", gitlab);
        root.put("embeddingEnabled", s.embeddingEnabled());
        root.put("retrievalMode", s.retrievalMode());
        root.put("retrievalStrategy", s.retrievalStrategy());
        root.put("identityPath", s.identityPath());
        root.put("allowServiceAccountImpersonation", s.allowServiceAccountImpersonation());
        root.put("serviceAccountAuthorizationRef", s.serviceAccountAuthorizationRef());
        root.put("claimRequireAllRepos", s.claimRequireAllRepos());
        root.put("multiRepoStrategy", s.multiRepoStrategy());
        root.put("rejectRollbackNode", s.rejectRollbackNode());
        root.put("retryDefault", s.retryDefault());
        return JsonUtil.toJson(root);
    }

    /**
     * 落库 JSON → 快照。
     *
     * <p><b>逐字段容错</b>：{@code config_json} 是 JSON 列，数据库没法保证字段齐全或类型正确
     * （这是选 JSON 列的代价，见 {@link CodegenConfig}）。缺字段 → 返回 null（= 保持默认）；
     * 整体不是合法 JSON → 抛异常，由 {@link #reloadFromPersisted()} 记为「读不出来」。</p>
     */
    ConfigSnapshot fromPersistedJson(String json) {
        Map<String, Object> root = JsonUtil.fromJson(json, new TypeReference<Map<String, Object>>() {
        });
        if (root == null) {
            throw new IllegalStateException("config_json 不是合法的 JSON 对象，无法解析");
        }
        Map<String, Object> gitlab = mapOf(root.get("gitlab"));
        return new ConfigSnapshot(
                intVal(root, "maxConcurrency"),
                intVal(root, "queueCapacity"),
                intVal(root, "lockTtlSeconds"),
                boolVal(gitlab, "enabled"),
                boolVal(gitlab, "mock"),
                strVal(gitlab, "endpoint"),
                decryptSecret(strVal(gitlab, "tokenEnc")),
                decryptSecret(strVal(gitlab, "webhookSecretEnc")),
                strVal(gitlab, "defaultBranch"),
                intVal(gitlab, "timeoutSeconds"),
                boolVal(root, "embeddingEnabled"),
                strVal(root, "retrievalMode"),
                strVal(root, "retrievalStrategy"),
                strVal(root, "identityPath"),
                boolVal(root, "allowServiceAccountImpersonation"),
                strVal(root, "serviceAccountAuthorizationRef"),
                boolVal(root, "claimRequireAllRepos"),
                strVal(root, "multiRepoStrategy"),
                strVal(root, "rejectRollbackNode"),
                intVal(root, "retryDefault"));
    }

    /** 空串 → 空串（不加密空值，避免把「没配置」变成一段密文）；非空 → {@code v1:} 密文。 */
    private String encryptSecret(String plaintext) {
        if (plaintext == null || plaintext.isBlank()) {
            return "";
        }
        return cryptoService.encrypt(plaintext);
    }

    /** 空串 → 空串；密文无法解开时抛错（由上层记「配置读不出来」，不下发明文外的半成品）。 */
    private String decryptSecret(String encrypted) {
        if (encrypted == null || encrypted.isBlank()) {
            return encrypted == null ? null : "";
        }
        return cryptoService.decrypt(encrypted);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOf(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static String strVal(Map<String, Object> map, String key) {
        Object v = map.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static Boolean boolVal(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (v instanceof Boolean b) {
            return b;
        }
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : Boolean.parseBoolean(s);
    }

    private static Integer intVal(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (v instanceof Number n) {
            return n.intValue();
        }
        if (v == null) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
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

    /**
     * 配置快照（内存态，<b>含明文密钥</b>）。
     *
     * <p>字段可为 null：null 表示「这一项没有值」——读取落库 JSON 时用它区分
     * 「库里没存」与「存了空串」，前者保持当前值（即 yml 默认）。</p>
     *
     * @param maxConcurrency                最大并发数
     * @param queueCapacity                 排队容量
     * @param lockTtlSeconds                锁 TTL
     * @param gitlabEnabled                 GitLab 集成开关
     * @param gitlabMock                    GitLab mock 开关
     * @param gitlabEndpoint                GitLab 地址
     * @param gitlabToken                   GitLab token（<b>明文</b>）
     * @param gitlabWebhookSecret           webhook secret（<b>明文</b>）
     * @param gitlabDefaultBranch           默认分支
     * @param gitlabTimeoutSeconds          HTTP 超时
     * @param embeddingEnabled              embedding 开关
     * @param retrievalMode                 检索模式
     * @param retrievalStrategy             检索策略（KEYWORD/VECTOR）
     * @param identityPath                  提交身份路径
     * @param allowServiceAccountImpersonation 服务账号代提交开关
     * @param serviceAccountAuthorizationRef   特例授权引用
     * @param claimRequireAllRepos          认领是否要求全仓库
     * @param multiRepoStrategy             多仓库策略
     * @param rejectRollbackNode            打回回退节点
     * @param retryDefault                  重试次数上限
     */
    record ConfigSnapshot(
            Integer maxConcurrency,
            Integer queueCapacity,
            Integer lockTtlSeconds,
            Boolean gitlabEnabled,
            Boolean gitlabMock,
            String gitlabEndpoint,
            String gitlabToken,
            String gitlabWebhookSecret,
            String gitlabDefaultBranch,
            Integer gitlabTimeoutSeconds,
            Boolean embeddingEnabled,
            String retrievalMode,
            String retrievalStrategy,
            String identityPath,
            Boolean allowServiceAccountImpersonation,
            String serviceAccountAuthorizationRef,
            Boolean claimRequireAllRepos,
            String multiRepoStrategy,
            String rejectRollbackNode,
            Integer retryDefault) {
    }
}
