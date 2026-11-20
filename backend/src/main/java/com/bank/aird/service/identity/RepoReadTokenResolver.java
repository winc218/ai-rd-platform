package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitHubConfig;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.entity.Repo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * <b>读仓库</b>（索引 / 拉归档 / 查分支）时使用的 Access Token 解析器——<b>读路径唯一入口</b>。
 *
 * <p><b>为什么需要它</b>：索引链路原来直接传 {@code null} token，于是对私有仓库一律 404。
 * 原因不是「忘了传」，而是<b>没有一处能回答「该用谁的 token」</b>：仓库上的 {@code credentialRef}
 * 只指向系统环境变量，用户在「我的 Git 凭据」里绑的 PAT 从来没被读过。于是「用户绑了凭据」
 * 对仓库读取毫无作用——绑定成功、索引照旧失败，这不是缺个参数，是链路断了。</p>
 *
 * <p><b>解析顺序（先专后通用）</b>：</p>
 * <ol>
 *   <li><b>仓库绑定凭据</b>：{@code repo.credentialRef}（约定 {@code env:VAR_NAME} 或直接给环境变量名）。
 *       仓库级配置优先——它表达的是「这个仓库就该用这把钥匙」。</li>
 *   <li><b>当前用户的个人凭据</b>：{@code GitCredentialService.decryptForUse(userId, repoId)}
 *       （仓库级优先、其次默认，PAT 优先于 OAUTH；状态非 ACTIVE 或已过期会被跳过）。
 *       明文只在这一层存在，用完立即 {@link PushCredential#clearSecret()}。</li>
 *   <li><b>平台全局 Token</b>：{@code app.gitlab.token} / {@code app.github.token}，
 *       按 {@code repo.provider} 取，<b>绝不跨平台回退</b>（拿 GitLab 的 token 去调 GitHub
 *       等于把凭据发给了错误的对象）。</li>
 * </ol>
 *
 * <p><b>取不到时不许静默匿名请求</b>：{@link #requireToken} 直接抛错。匿名请求对私有仓库只会
 * 得到 404，而 404 会被上层读成「项目路径配错了」——把凭据问题误诊成配置问题，
 * 排查方向直接跑偏，比明确报错更费时间。</p>
 *
 * <p><b>只服务读路径</b>：写路径（push / 建 MR）用的是<b>牵头人本人的凭据</b>
 * （路径A，见 {@code CommitIdentity} / {@code CodegenIdentityService}），语义是「谁生成谁署名」，
 * 与本类「用谁的钥匙开门读代码」不是一回事，不要合并。</p>
 *
 * <p><b>依赖为什么是 {@link ObjectProvider}</b>：{@link GitCredentialService} 依赖
 * {@code GitLabSyncService}，而 {@code GitLabSyncService} 依赖索引服务——构造期直接注入会形成环。
 * 用 provider 延迟到<b>真正解析时</b>再取，构造期不触发，环就断了。</p>
 */
@Component
public class RepoReadTokenResolver {

    private static final Logger log = LoggerFactory.getLogger(RepoReadTokenResolver.class);

    /** 凭据来源（用于日志与错误信息，便于判断「到底缺哪一层」）。 */
    public enum Source {
        REPO_BINDING("仓库绑定凭据 credentialRef"),
        USER_CREDENTIAL("个人 Git 凭据"),
        GLOBAL_CONFIG("平台全局 Token"),
        NONE("无可用凭据");

        private final String label;

        Source(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    /**
     * 解析结果。
     *
     * @param token  明文 token（<b>永不为 null</b>；取不到时为空串）
     * @param source 来源
     */
    public record ResolvedToken(String token, Source source) {

        /** 是否有可用 token。 */
        public boolean present() {
            return token != null && !token.isBlank();
        }
    }

    private final ObjectProvider<GitCredentialService> credentialProvider;
    private final GitLabConfig gitLabConfig;
    private final GitHubConfig gitHubConfig;

    public RepoReadTokenResolver(ObjectProvider<GitCredentialService> credentialProvider,
                                 GitLabConfig gitLabConfig,
                                 GitHubConfig gitHubConfig) {
        this.credentialProvider = credentialProvider;
        this.gitLabConfig = gitLabConfig;
        this.gitHubConfig = gitHubConfig;
    }

    /**
     * 按「仓库绑定 → 个人凭据 → 全局 Token」解析读凭据。
     *
     * @param repo   目标仓库
     * @param userId 当前用户（可空；为空时跳过个人凭据这一层，用于后台任务）
     * @return 解析结果（token 永不为 null，取不到时为空串）
     */
    public ResolvedToken resolve(Repo repo, Long userId) {
        if (repo == null) {
            return new ResolvedToken("", Source.NONE);
        }

        String bound = envValue(repo.getCredentialRef());
        if (bound != null) {
            return new ResolvedToken(bound, Source.REPO_BINDING);
        }

        String personal = personalToken(userId, repo.getId());
        if (personal != null) {
            return new ResolvedToken(personal, Source.USER_CREDENTIAL);
        }

        String global = globalToken(repo);
        if (global != null && !global.isBlank()) {
            return new ResolvedToken(global, Source.GLOBAL_CONFIG);
        }
        return new ResolvedToken("", Source.NONE);
    }

    /**
     * 取读凭据，取不到就<b>失败</b>（不静默匿名请求）。
     *
     * @param repo    目标仓库
     * @param userId  当前用户（可空）
     * @param purpose 用途描述（进错误信息，如「代码索引」）
     * @return 非空 token
     * @throws BusinessException 三层都取不到
     */
    public String requireToken(Repo repo, Long userId, String purpose) {
        ResolvedToken resolved = resolve(repo, userId);
        if (resolved.present()) {
            log.debug("读凭据解析成功：repo={} source={} purpose={}",
                    repo == null ? null : repo.getId(), resolved.source(), purpose);
            return resolved.token();
        }
        String name = repo == null ? "" : "「" + repo.getName() + "」";
        throw new BusinessException(400, "仓库" + name + "未配置可用凭据（" + purpose + "需要读取仓库）："
                + "请到「我的 Git 凭据」绑定个人 Token，或为该仓库配置系统凭据"
                + "（credentialRef 指向的环境变量 / app.gitlab.token）。"
                + "匿名读取对私有仓库只会得到 404，平台不会用匿名请求代替。");
    }

    // ---------- 内部：三层 ----------

    /** {@code credentialRef} → 环境变量值；未配置或变量为空时返回 null。 */
    private String envValue(String credentialRef) {
        if (credentialRef == null || credentialRef.isBlank()) {
            return null;
        }
        String envVar = credentialRef.startsWith("env:") ? credentialRef.substring(4) : credentialRef;
        if (envVar.isBlank()) {
            return null;
        }
        String v = System.getenv(envVar);
        return v == null || v.isBlank() ? null : v;
    }

    /** 个人凭据明文（用完即清）；无 userId / 无有效凭据时返回 null。 */
    private String personalToken(Long userId, Long repoId) {
        if (userId == null) {
            return null;
        }
        GitCredentialService service = credentialProvider.getIfAvailable();
        if (service == null) {
            return null;
        }
        PushCredential cred = service.decryptForUse(userId, repoId);
        if (cred == null || !cred.hasSecret()) {
            if (cred != null) {
                cred.clearSecret();
            }
            return null;
        }
        try {
            String secret = cred.secret();
            return secret == null || secret.isBlank() ? null : secret;
        } finally {
            // 明文只在内存里存在这一瞬；无论成功失败都要清零
            cred.clearSecret();
        }
    }

    /** 平台全局 token（按 provider，不跨平台回退）。 */
    private String globalToken(Repo repo) {
        if (isGitHub(repo)) {
            return gitHubConfig.getToken();
        }
        return gitLabConfig.getToken();
    }

    /** provider 为空/未知一律按 GITLAB 处理（与 {@code Repo.provider} 默认值一致）。 */
    private boolean isGitHub(Repo repo) {
        return repo != null && "GITHUB".equalsIgnoreCase(
                repo.getProvider() == null ? "" : repo.getProvider().trim());
    }
}
