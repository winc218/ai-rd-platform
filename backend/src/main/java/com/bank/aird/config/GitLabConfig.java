package com.bank.aird.config;

import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * GitLab 集成配置（对齐 07 §4）。
 *
 * <p>凭据仅存引用，不存明文；Token 由环境变量注入。相关 REST 调用在 T04（GitLabSyncService）落地。</p>
 */
@Configuration
@Data
public class GitLabConfig {

    /** 是否启用 GitLab 集成（内网接入后开启）。 */
    @Value("${app.gitlab.enabled:false}")
    private boolean enabled;

    /**
     * GitLab Mock 模式（开发环境无内网 GitLab 时默认 true）：
     * {@code true} 时 {@link com.bank.aird.infra.GitLabApiClient} 返回模拟响应并记录调用，
     * 使模式A 全链路（建分支/提交/建MR/回查）在无真实 GitLab 时也能跑通并写库。
     */
    @Value("${app.gitlab.mock:true}")
    private boolean mock = true;

    /** GitLab 端点（如 http://gitlab.intra）。 */
    @Value("${app.gitlab.endpoint:}")
    private String endpoint;

    /** 服务账号/默认访问 Token（仅存引用，明文由环境变量注入）。 */
    @Value("${app.gitlab.token:}")
    private String token;

    /** Webhook 签名 secret token（校验回调合法性）。 */
    @Value("${app.gitlab.webhook-secret:}")
    private String webhookSecret;

    /** 默认分支基线。 */
    @Value("${app.gitlab.default-branch:main}")
    private String defaultBranch;

    /** HTTP 超时（秒）。 */
    @Value("${app.gitlab.timeout-seconds:30}")
    private int timeoutSeconds;

    /**
     * Mock 模式下的「未注册邮箱」清单（逗号分隔，小写；对齐 07 §16.3.7 R3 邮箱↔GitLab 用户映射校验）。
     * Mock 模式：清单内邮箱视为<b>未注册</b> GitLab 用户，其余视为已注册（真实模式以 GitLab 返回为准）。
     */
    @Value("${app.gitlab.mock-unregistered-emails:}")
    private String mockUnregisteredEmails = "";

    /** Mock 未注册邮箱清单（小写归一、去空）。 */
    public java.util.List<String> mockUnregisteredList() {
        java.util.List<String> list = new java.util.ArrayList<>();
        if (mockUnregisteredEmails == null || mockUnregisteredEmails.isBlank()) {
            return list;
        }
        for (String e : mockUnregisteredEmails.split(",")) {
            String v = e.trim().toLowerCase(java.util.Locale.ROOT);
            if (!v.isEmpty()) {
                list.add(v);
            }
        }
        return list;
    }

    /**
     * 服务账号显示名（Mock 模式下：当提交以<b>服务账号 Token</b> 鉴权时，committer 记为服务账号
     * ——对齐真实 GitLab「committer = 执行 API 调用的账号」，使 E2E 能如实暴露「committer 实为服务账号」）。
     */
    @Value("${app.gitlab.service-account-name:平台服务账号}")
    private String serviceAccountName = "平台服务账号";

    /** 服务账号邮箱（Mock committer 邮箱）。 */
    @Value("${app.gitlab.service-account-email:service-account@platform.local}")
    private String serviceAccountEmail = "service-account@platform.local";
}
