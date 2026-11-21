package com.bank.aird.dto.codegen;

/**
 * 代码生成系统配置视图（对齐 07 §9.7 接口 44）。
 *
 * <p><b>敏感项掩码</b>：GitLab token / webhook secret <b>不得明文回显</b>，本 VO 仅返回掩码串
 * （如 {@code ****abcd}）。统一汇聚 T01~T04 已落地的配置键。</p>
 *
 * <p><b>{@code configLoadedFromDb}</b>：本次运行是否真的从库（{@code codegen_config}）读到了配置。
 * {@code false} 有两种情形，界面必须都能解释清楚：① 首次运行、库里还没有行；
 * ② 行存在但读不出来（JSON 坏了 / 密文解不开），此时服务已回落到 {@code application.yml} 默认值并打了
 * {@code log.error}。<b>这个字段存在的意义就是不让「回落到默认值」悄悄发生</b>——
 * 没有它，界面上一堆值看起来都「配好了」，其实是默认值。</p>
 */
public record CodegenConfigVO(
        Integer maxConcurrency,
        Integer queueCapacity,
        Integer lockTtlSeconds,
        String lockStore,
        GitlabConfigVO gitlab,
        Boolean embeddingEnabled,
        String retrievalMode,
        String retrievalStrategy,
        String identityPath,
        Boolean allowServiceAccountImpersonation,
        String serviceAccountAuthorizationRef,
        Boolean claimRequireAllRepos,
        String multiRepoStrategy,
        String rejectRollbackNode,
        Integer retryDefault,
        Boolean configLoadedFromDb) {

    /**
     * GitLab 连接配置（token/webhook secret 掩码返回）。
     */
    public record GitlabConfigVO(
            Boolean enabled,
            Boolean mock,
            String endpoint,
            String tokenMasked,
            String webhookSecretMasked,
            String defaultBranch,
            Integer timeoutSeconds) {
    }
}
