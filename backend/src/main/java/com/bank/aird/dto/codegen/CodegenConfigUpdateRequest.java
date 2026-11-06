package com.bank.aird.dto.codegen;

/**
 * 代码生成系统配置更新请求（对齐 07 §9.7 接口 44）。
 *
 * <p>所有字段<b>可空</b>：为 {@code null} 表示不修改。</p>
 *
 * <p><b>敏感项写入约定</b>：{@code gitlab.token} / {@code gitlab.webhookSecret} 仅以明文入参；为 {@code null}
 * 或空白表示<b>保持原值不变</b>（避免掩码串被回写覆盖真实密钥）。</p>
 *
 * <p><b>服务账号代提交（60-3）</b>：{@code allowServiceAccountImpersonation=true} 时<b>必须</b>提供
 * {@code authorizationRef}（特例授权留痕：授权人/授权时间/授权范围），否则拒绝。</p>
 */
public record CodegenConfigUpdateRequest(
        Integer maxConcurrency,
        Integer queueCapacity,
        Integer lockTtlSeconds,
        String lockStore,
        GitlabUpdate gitlab,
        Boolean embeddingEnabled,
        String retrievalMode,
        String retrievalStrategy,
        String identityPath,
        Boolean allowServiceAccountImpersonation,
        Boolean claimRequireAllRepos,
        String multiRepoStrategy,
        String rejectRollbackNode,
        Integer retryDefault,
        String authorizationRef) {

    /**
     * GitLab 连接配置更新（token / webhookSecret 为空则保持原值）。
     */
    public record GitlabUpdate(
            Boolean enabled,
            Boolean mock,
            String endpoint,
            String token,
            String webhookSecret,
            String defaultBranch,
            Integer timeoutSeconds) {
    }
}
