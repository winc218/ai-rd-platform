package com.bank.aird.config;

import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * GitHub 集成配置（与 {@link GitLabConfig} 平级，互不影响）。
 *
 * <p><b>与 GitLab 的关系</b>：v1.2 之前的代码托管集成全部按 GitLab 实现，那套配置（{@code app.gitlab.*}）
 * 一个字段都不动；本类只承载 GitHub 侧的端点与开关。一个仓库走哪家由 {@code repo.provider} 决定
 * （V24 迁移引入，默认 GITLAB），不是全局开关——同一套平台里可以既有 GitLab 仓库也有 GitHub 仓库。</p>
 *
 * <p><b>凭据</b>：与 GitLab 同样的纪律，库中只存引用（{@code repo.credentialRef}），明文由环境变量注入，
 * 本类不落库、不外显。</p>
 */
@Configuration
@Data
public class GitHubConfig {

    /** 是否启用 GitHub 集成（默认 false：没有配置时不影响任何既有行为）。 */
    @Value("${app.github.enabled:false}")
    private boolean enabled;

    /**
     * GitHub Mock 模式（无外网 / 无 PAT 时默认 true）：返回模拟响应，使模式A 全链路在无真实
     * GitHub 时也能跑通。真实模式需同时把 mock 置 false 并配好 token。
     */
    @Value("${app.github.mock:true}")
    private boolean mock = true;

    /**
     * GitHub API 端点。默认 api.github.com；企业版填 {@code https://<host>/api/v3}。
     * 形如 {@code https://api.github.com}，不带尾随斜杠。
     */
    @Value("${app.github.endpoint:https://api.github.com}")
    private String endpoint = "https://api.github.com";

    /** 服务账号/默认 PAT（仅存引用，明文由环境变量注入；classic token 或 fine-grained 均可）。 */
    @Value("${app.github.token:}")
    private String token;

    /** 默认分支基线。 */
    @Value("${app.github.default-branch:main}")
    private String defaultBranch = "main";

    /** HTTP 超时（秒）。 */
    @Value("${app.github.timeout-seconds:30}")
    private int timeoutSeconds = 30;

    /** GitHub API 版本头（GitHub 要求显式声明，否则部分端点的返回结构会漂移）。 */
    @Value("${app.github.api-version:2022-11-28}")
    private String apiVersion = "2022-11-28";
}
