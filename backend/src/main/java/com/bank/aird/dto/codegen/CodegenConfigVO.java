package com.bank.aird.dto.codegen;

/**
 * 代码生成系统配置视图（对齐 07 §9.7 接口 44）。
 *
 * <p><b>敏感项掩码</b>：GitLab token / webhook secret <b>不得明文回显</b>，本 VO 仅返回掩码串
 * （如 {@code ****abcd}）。统一汇聚 T01~T04 已落地的配置键。</p>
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
        Integer retryDefault) {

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
