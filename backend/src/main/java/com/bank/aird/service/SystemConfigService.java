package com.bank.aird.service;

import com.bank.aird.config.CodeGenConcurrencyConfig;
import com.bank.aird.config.GitIdentityConfig;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.config.RepoRetrievalConfig;
import com.bank.aird.dto.system.SystemRuntimeConfigVO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.util.Arrays;

/**
 * 系统运行配置只读服务（{@code GET /api/v1/system-config}）。
 *
 * <p><b>数据来源</b>：全部取自当前进程的生效配置（{@code application.yml} + 环境变量 + 进程内运行时覆盖），
 * <b>不新建配置表</b>，因此不会出现「页面值」与「运行值」双写不一致。</p>
 *
 * <p><b>【安全红线 · 必读】本服务为只读白名单，禁止扩展为返回任意配置：</b></p>
 * <ol>
 *   <li>每个字段<b>逐字段显式取值</b>后写入 VO 的具名属性；<b>严禁</b>返回整个 {@link Environment}、
 *       {@code @ConfigurationProperties} 对象、{@code Map} 全量或 {@code getProperty("*")} 枚举结果；</li>
 *   <li><b>绝不返回</b>：{@code *secret*}、{@code *password*}、{@code *token*}、{@code *access-key*}、
 *       {@code *secret-key*}、{@code AES_KEY_REF}、凭据加密密钥（含 {@code app.credential.*}）；</li>
 *   <li>敏感项只以布尔/枚举表达：{@code webhookSecretConfigured}、{@code redisConfigured}、
 *       {@code obsConfigured}。敏感键（如 OBS 密钥）在下方仅用于计算布尔值，
 *       <b>不写入字段、不落日志、不出接口</b>；</li>
 *   <li>端点类字段（数据库 URL / Redis host / OBS endpoint）属于「接入信息」而非密钥，
 *       但数据库 URL 仍经 {@link #sanitizeJdbcUrl(String)} 剔除账号口令与查询参数。</li>
 * </ol>
 */
@Service
public class SystemConfigService {

    /** 仓库 push webhook 回调路径（与 GitLabWebhookController 映射一致，仅路径不含密钥）。 */
    private static final String REPO_WEBHOOK_PATH = "/api/v1/repos/{repoId}/webhook/push";

    /** MR approve 回调路径（与 GitLabMrWebhookController 映射一致，仅路径不含密钥）。 */
    private static final String APPROVE_WEBHOOK_PATH = "/api/v1/webhooks/gitlab/mr-approval";

    private final Environment environment;
    private final CodeGenConcurrencyConfig concurrencyConfig;
    private final GitLabConfig gitLabConfig;
    private final RepoRetrievalConfig retrievalConfig;
    private final GitIdentityConfig gitIdentityConfig;

    /** 分布式锁后端（启动期锁定项，运行时不可改）。 */
    @Value("${app.codegen.lock-store:memory}")
    private String lockStore = "memory";

    /** 单仓库文件数上限（仓库索引策略卡；与 RepoRetrievalConfig 同源同键）。 */
    @Value("${app.repo.index.batch-size:500}")
    private int indexBatchSize = 500;

    /** 索引临时目录。 */
    @Value("${app.repo.index.tmp-dir:./data/repo-index}")
    private String indexTmpDir = "./data/repo-index";

    /** 索引 Mock 开关。 */
    @Value("${app.repo.index.mock:true}")
    private boolean indexMock = true;

    /** 当前激活 Profile（用于页面标注运行环境，不含敏感信息）。 */
    @Value("${spring.profiles.active:default}")
    private String activeProfile = "default";

    public SystemConfigService(Environment environment,
                               CodeGenConcurrencyConfig concurrencyConfig,
                               GitLabConfig gitLabConfig,
                               RepoRetrievalConfig retrievalConfig,
                               GitIdentityConfig gitIdentityConfig) {
        this.environment = environment;
        this.concurrencyConfig = concurrencyConfig;
        this.gitLabConfig = gitLabConfig;
        this.retrievalConfig = retrievalConfig;
        this.gitIdentityConfig = gitIdentityConfig;
    }

    /**
     * 读取当前生效的 5 组配置（只读，白名单）。
     *
     * @return 只读配置视图
     */
    public SystemRuntimeConfigVO current() {
        return new SystemRuntimeConfigVO(
                infrastructure(),
                concurrency(),
                webhook(),
                vectorRetrieval(),
                repoIndex(),
                reportPolicy(),
                gitIdentityPolicy());
    }

    /**
     * 报告接收策略的生效值。
     *
     * <p>原始值与生效值都给：配错时两者不一致，页面上一眼能看出来（解析规则只有一份，
     * 在 {@code SelfDeclaredPolicy}，与本服务不各写一套）。</p>
     */
    private SystemRuntimeConfigVO.ReportPolicyVO reportPolicy() {
        // 默认值复用 SelfDeclaredPolicy.DEFAULT，不在第二个地方再写一次字面量：
        // 两处默认值一旦漂开，就会出现「页面显示 ACCEPT、实际按 BLOCK 跑」这种最难查的错。
        String raw = environment.getProperty(com.bank.aird.service.report.SelfDeclaredPolicy.KEY,
                com.bank.aird.service.report.SelfDeclaredPolicy.DEFAULT);
        return new SystemRuntimeConfigVO.ReportPolicyVO(raw,
                com.bank.aird.service.report.SelfDeclaredPolicy.effective(raw),
                com.bank.aird.service.report.SelfDeclaredPolicy.blocked(raw));
    }

    /**
     * Git 身份策略的生效值（v1.3：邮箱域校验开关）。
     *
     * <p>键名也一并返回：运维确认「现在是关的」之后，下一步就是照着键去改，
     * 不该让他再去翻一遍文档找 {@code app.git-identity.enforce-domain} 怎么拼。</p>
     */
    private SystemRuntimeConfigVO.GitIdentityPolicyVO gitIdentityPolicy() {
        boolean enforce = gitIdentityConfig.isEnforceDomain();
        String note = enforce
                ? "已开启：gitEmail 必须不属于个人邮箱域、且属于行内白名单，否则阻断代码生成"
                : "已关闭（默认）：平台不校验邮箱域；gitEmail 仍必填、仍要求已验证、仍全局唯一。"
                        + "注意：这不改变「提交身份是作者自述（A1）」——平台从不验证提交人是谁";
        return new SystemRuntimeConfigVO.GitIdentityPolicyVO(
                enforce,
                "app.git-identity.enforce-domain",
                gitIdentityConfig.allowedDomainList(),
                gitIdentityConfig.blockedDomainList(),
                gitIdentityConfig.isRequireVerified(),
                note);
    }

    // ---------- ① 基础设施接入 ----------

    /**
     * 基础设施接入（GoldenDB / Redis / 华为 OBS）。
     *
     * <p>仅输出「类型 + 端点 + 是否已配置」；<b>不含任何口令/密钥</b>。</p>
     *
     * @return 基础设施视图
     */
    private SystemRuntimeConfigVO.InfrastructureVO infrastructure() {
        return new SystemRuntimeConfigVO.InfrastructureVO(activeProfile, database(), redis(), obs());
    }

    /**
     * 数据库接入状态。
     *
     * @return 数据库视图（端点已脱敏）
     */
    private SystemRuntimeConfigVO.DatabaseVO database() {
        String url = sanitizeJdbcUrl(environment.getProperty("spring.datasource.url", ""));
        return new SystemRuntimeConfigVO.DatabaseVO(databaseType(url), url, !url.isBlank());
    }

    /**
     * 由 JDBC URL 推断数据库类型（仅用于页面展示）。
     *
     * @param url 已脱敏的 JDBC URL
     * @return 类型文案
     */
    private String databaseType(String url) {
        String lower = url == null ? "" : url.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("jdbc:mysql")) {
            // GoldenDB 走 MySQL 协议，二者共用一个驱动，页面按行内口径标注
            return "GoldenDB / MySQL";
        }
        if (lower.contains("jdbc:h2")) {
            return "H2（MySQL 兼容模式·开发演示）";
        }
        return "未识别";
    }

    /**
     * Redis 接入状态（<b>不读取、不返回密码</b>）。
     *
     * @return Redis 视图
     */
    private SystemRuntimeConfigVO.RedisVO redis() {
        String cacheType = environment.getProperty("app.cache.type", "memory");
        String host = environment.getProperty("spring.data.redis.host", "");
        String port = environment.getProperty("spring.data.redis.port", "6379");
        // 视为「已接入」的唯一口径：缓存实现已切到 redis（此时连接参数才真正生效）
        boolean configured = "redis".equalsIgnoreCase(cacheType == null ? "" : cacheType.trim());
        String endpoint = (host == null || host.isBlank()) ? "" : host.trim() + ":" + port;
        return new SystemRuntimeConfigVO.RedisVO(configured, cacheType, endpoint);
    }

    /**
     * 华为 OBS / S3 / 本地存储接入状态（<b>只返回布尔与端点，绝不返回 access-key / secret-key</b>）。
     *
     * @return 存储视图
     */
    private SystemRuntimeConfigVO.ObsVO obs() {
        String storageType = environment.getProperty("app.storage.type", "local");
        boolean isObs = "obs".equalsIgnoreCase(storageType == null ? "" : storageType.trim());
        boolean isS3 = "s3".equalsIgnoreCase(storageType == null ? "" : storageType.trim());
        // 端点/桶名按存储类型取对应前缀；本地磁盘模式无端点
        String prefix = isObs ? "app.storage.obs." : (isS3 ? "app.storage.s3." : "app.storage.obs.");
        String endpoint = env(prefix + "endpoint");
        String bucket = env(prefix + "bucket");
        String basePath = env(prefix + "base-path");
        if (!isObs && !isS3) {
            endpoint = "";
            bucket = "";
            basePath = "";
        }
        // 密钥仅用于「是否已配置」的判断：只在本方法内取布尔，不保存、不输出
        boolean secretPresent = !env(prefix + "access-key").isBlank()
                && !env(prefix + "secret-key").isBlank();
        boolean configured = (isObs || isS3) && secretPresent && !endpoint.isBlank() && !bucket.isBlank();
        return new SystemRuntimeConfigVO.ObsVO(storageType, configured, endpoint, bucket, basePath);
    }

    // ---------- ② 并发控制 ----------

    /**
     * 并发控制（架构 §7 · 决策3）：最大并发数 / 队列容量 / 锁后端 / 锁 TTL。
     *
     * @return 并发控制视图
     */
    private SystemRuntimeConfigVO.ConcurrencyVO concurrency() {
        return new SystemRuntimeConfigVO.ConcurrencyVO(
                concurrencyConfig.getMaxConcurrency(),
                concurrencyConfig.getQueueCapacity(),
                lockStore == null ? "memory" : lockStore.trim(),
                concurrencyConfig.getLockTtlSeconds());
    }

    // ---------- ③ Webhook 配置 ----------

    /**
     * Webhook 配置（架构 §5.3）：<b>只返回 secret 是否已配置，绝不回显 secret 值</b>。
     *
     * @return Webhook 视图
     */
    private SystemRuntimeConfigVO.WebhookVO webhook() {
        String secret = gitLabConfig.getWebhookSecret();
        boolean secretConfigured = secret != null && !secret.isBlank();
        return new SystemRuntimeConfigVO.WebhookVO(
                secretConfigured,
                gitLabConfig.isEnabled(),
                gitLabConfig.isMock(),
                gitLabConfig.getDefaultBranch(),
                REPO_WEBHOOK_PATH,
                APPROVE_WEBHOOK_PATH);
    }

    // ---------- ④ 向量检索 ----------

    /**
     * 向量检索（embedding 可插拔）：模式 / 策略 / 是否启用 / 模型名。
     *
     * @return 向量检索视图
     */
    private SystemRuntimeConfigVO.VectorRetrievalVO vectorRetrieval() {
        String model = retrievalConfig.getEmbeddingModel() == null ? "" : retrievalConfig.getEmbeddingModel();
        double threshold = retrievalConfig.getConfidenceThreshold() == null
                ? 0.0d : retrievalConfig.getConfidenceThreshold().doubleValue();
        return new SystemRuntimeConfigVO.VectorRetrievalVO(
                retrievalConfig.getMode(),
                retrievalConfig.getStrategy() == null ? null : retrievalConfig.getStrategy().name(),
                retrievalConfig.isEmbeddingEnabled(),
                model,
                retrievalConfig.getTopK(),
                threshold);
    }

    // ---------- ⑤ 仓库索引策略 ----------

    /**
     * 仓库索引策略（架构 §5 三层架构）：文件数上限 / 批量大小 / 临时目录 / Mock 开关。
     *
     * @return 仓库索引视图
     */
    private SystemRuntimeConfigVO.RepoIndexVO repoIndex() {
        return new SystemRuntimeConfigVO.RepoIndexVO(
                retrievalConfig.getMaxRepoFiles(),
                indexBatchSize,
                indexTmpDir,
                indexMock);
    }

    // ---------- 工具 ----------

    /**
     * 读取配置键（缺失返回空串，永不返回 null）。
     *
     * @param key 配置键
     * @return 值或空串
     */
    private String env(String key) {
        String value = environment.getProperty(key, "");
        return value == null ? "" : value.trim();
    }

    /**
     * JDBC URL 脱敏：剔除 {@code user:pass@} 账号口令段与 {@code ?} 之后的查询参数。
     *
     * <p>即使运维在 URL 中直接内嵌了账号口令（不规范但常见），也不会经由本接口外泄。</p>
     *
     * @param rawUrl 原始 JDBC URL
     * @return 脱敏后的 URL（仅 host:port/database）
     */
    static String sanitizeJdbcUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "";
        }
        String url = rawUrl.trim();
        int queryIndex = url.indexOf('?');
        if (queryIndex >= 0) {
            url = url.substring(0, queryIndex);
        }
        int schemeEnd = url.indexOf("//");
        if (schemeEnd >= 0) {
            int at = url.indexOf('@', schemeEnd + 2);
            if (at >= 0) {
                url = url.substring(0, schemeEnd + 2) + url.substring(at + 1);
            }
        }
        return url;
    }

    /**
     * 当前激活 Profile 列表（供日志/排障用，不含敏感信息）。
     *
     * @return Profile 数组
     */
    public String[] activeProfiles() {
        return Arrays.copyOf(environment.getActiveProfiles(), environment.getActiveProfiles().length);
    }
}
