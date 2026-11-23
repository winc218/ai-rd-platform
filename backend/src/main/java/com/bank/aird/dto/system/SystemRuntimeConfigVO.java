package com.bank.aird.dto.system;

/**
 * 系统运行配置只读视图（接口 {@code GET /api/v1/system-config}）。
 *
 * <p><b>安全红线</b>：本 VO 是<b>显式白名单</b>——每个字段逐一取值，<b>不</b>接受
 * {@code Environment} / {@code @ConfigurationProperties} 对象或 Map 直出，因此<b>不可能</b>
 * 因新增配置键而被动泄漏 {@code *secret*} / {@code *password*} / {@code *token*} /
 * {@code *access-key*} / {@code *secret-key*} / {@code AES_KEY_REF} 等敏感值。</p>
 *
 * <p>敏感项一律只以布尔或枚举暴露：{@code webhookSecretConfigured}、{@code redisConfigured}、
 * {@code obsConfigured} 等；<b>新增字段前必须先评估是否含密钥</b>。</p>
 *
 * @param infrastructure   基础设施接入（GoldenDB / Redis / 华为 OBS，外部提供、平台不自建）
 * @param concurrency      并发控制（架构 §7 · 决策3）
 * @param webhook          GitLab Webhook 配置（架构 §5.3）
 * @param vectorRetrieval  向量检索（embedding 可插拔）
 * @param repoIndex        仓库索引策略（架构 §5 三层架构）
 * @param report           测试报告接收策略（v3.2：自证开关的<b>生效值</b>）
 * @param gitIdentity      Git 身份策略（v1.3：邮箱域校验开关的<b>生效值</b>）
 */
public record SystemRuntimeConfigVO(
        InfrastructureVO infrastructure,
        ConcurrencyVO concurrency,
        WebhookVO webhook,
        VectorRetrievalVO vectorRetrieval,
        RepoIndexVO repoIndex,
        ReportPolicyVO report,
        GitIdentityPolicyVO gitIdentity) {

    /**
     * Git 身份策略的<b>生效值</b>（v1.3）。
     *
     * <p><b>为什么要把这个开关摆到只读配置里</b>：{@code app.git-identity.enforce-domain} 默认关闭，
     * 而「关闭」意味着平台不再校验邮箱域。如果页面上看不到当前取值，运维只能靠猜——
     * 之前 {@code report.self-declared-policy} 就是这么坑过一次（配错静默回落，无人可查）。
     * 这里把开关、两道域闸的名单、以及一句话解释一起给出来。</p>
     *
     * <p><b>不是密钥</b>：域名白/黑名单本身是公开口径，不含 token 与口令。</p>
     *
     * @param enforceDomain     是否强制校验邮箱域（{@code app.git-identity.enforce-domain} 的生效值）
     * @param enforceDomainKey  对应的配置键名（运维照着改，不用翻文档）
     * @param allowedDomains    白名单域（仅 {@code enforceDomain=true} 时参与判定）
     * @param blockedDomains    个人邮箱黑名单域（仅 {@code enforceDomain=true} 时参与判定）
     * @param requireVerified   是否要求 {@code gitEmailVerified=true}（<b>不受</b>上面开关影响）
     * @param note              一句话说明当前生效语义（直接可展示，避免前端自造措辞）
     */
    public record GitIdentityPolicyVO(
            boolean enforceDomain,
            String enforceDomainKey,
            java.util.List<String> allowedDomains,
            java.util.List<String> blockedDomains,
            boolean requireVerified,
            String note) {
    }

    /**
     * 报告接收策略的<b>生效值</b>（v3.2）。
     *
     * <p>为什么要把「生效值」摆出来：{@code app.report.self-declared-policy} 配错（尤其环境变量名
     * 拼错）时会静默回落 {@code ACCEPT}，运维以为已收紧、实际没有，事后无处可查。
     * 这里同时给出原始配置值与归一化后的生效值，差异一眼可见。</p>
     *
     * @param selfDeclaredPolicyRaw 原始配置值（未配置时为 null）
     * @param selfDeclaredPolicy    归一化后的生效值：ACCEPT / BLOCK
     * @param selfDeclaredBlocked   生效值是否为「拒绝采信自证报告」
     */
    public record ReportPolicyVO(String selfDeclaredPolicyRaw, String selfDeclaredPolicy,
                                 boolean selfDeclaredBlocked) {
    }

    /**
     * 基础设施接入状态。
     *
     * @param activeProfile 当前激活的 Spring Profile（如 dev / test / prod）
     * @param database      数据库（GoldenDB / MySQL / H2）
     * @param redis         Redis 缓存
     * @param obs           对象存储（华为 OBS / S3 / 本地磁盘）
     */
    public record InfrastructureVO(
            String activeProfile,
            DatabaseVO database,
            RedisVO redis,
            ObsVO obs) {
    }

    /**
     * 数据库接入。
     *
     * @param type       数据库类型（GoldenDB / MySQL / H2 等，供页面展示）
     * @param endpoint   连接端点（已脱敏：去除账号口令与查询参数，仅保留 host:port/db）
     * @param configured 是否已接入（端点非空即视为已配置）
     */
    public record DatabaseVO(String type, String endpoint, boolean configured) {
    }

    /**
     * Redis 接入（<b>不返回密码</b>）。
     *
     * @param configured 是否已启用 Redis（{@code app.cache.type=redis}）
     * @param cacheType  当前缓存实现（memory / redis）
     * @param endpoint   端点 host:port（无口令信息）
     */
    public record RedisVO(boolean configured, String cacheType, String endpoint) {
    }

    /**
     * 对象存储接入（<b>不返回 access-key / secret-key</b>）。
     *
     * @param storageType 存储类型（local / obs / s3）
     * @param configured  是否已完整配置（obs 模式下 endpoint + bucket + 密钥均非空）
     * @param endpoint    服务端点
     * @param bucket      桶名
     * @param basePath    对象键统一前缀
     */
    public record ObsVO(String storageType, boolean configured, String endpoint, String bucket, String basePath) {
    }

    /**
     * 并发控制（架构 §7 · 决策3）。
     *
     * @param maxConcurrency 最大并发代码生成数
     * @param queueCapacity  有界队列容量
     * @param lockStore      锁后端（memory / redis）
     * @param lockTtlSeconds 需求级锁 TTL（秒）
     */
    public record ConcurrencyVO(int maxConcurrency, int queueCapacity, String lockStore, int lockTtlSeconds) {
    }

    /**
     * Webhook 配置（架构 §5.3，<b>不返回 secret 值，仅返回是否已配置</b>）。
     *
     * @param secretConfigured   是否已配置 Webhook secret（true=已配置，false=未配置）
     * @param gitlabEnabled      GitLab 集成开关
     * @param mock               GitLab Mock 模式开关
     * @param defaultBranch      默认分支基线
     * @param repoWebhookPath    仓库 push webhook 回调路径
     * @param approveWebhookPath MR approve 回调路径
     */
    public record WebhookVO(boolean secretConfigured, boolean gitlabEnabled, boolean mock,
                            String defaultBranch, String repoWebhookPath, String approveWebhookPath) {
    }

    /**
     * 向量检索（embedding 可插拔，架构 §6.4）。
     *
     * @param mode                检索模式（auto / vector / keyword）
     * @param strategy            检索策略（KEYWORD / VECTOR）
     * @param embeddingEnabled    embedding 是否启用
     * @param embeddingModel      embedding 模型名（未配置为空）
     * @param topK                检索返回片段上限
     * @param confidenceThreshold 推测置信度阈值
     */
    public record VectorRetrievalVO(String mode, String strategy, boolean embeddingEnabled,
                                    String embeddingModel, int topK, double confidenceThreshold) {
    }

    /**
     * 仓库索引策略（架构 §5 三层架构）。
     *
     * @param maxRepoFiles 单仓库文件数上限
     * @param batchSize    批量解析文件数
     * @param tmpDir       索引临时目录
     * @param mock         索引 Mock 开关
     */
    public record RepoIndexVO(int maxRepoFiles, int batchSize, String tmpDir, boolean mock) {
    }
}
