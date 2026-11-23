package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitIdentityConfig;
import com.bank.aird.entity.User;
import com.bank.aird.enums.IdentityCheckResult;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.GitLabSyncService;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/**
 * Git 身份校验器（对齐 07 §16.2 / §16.7.3 / PRD §4L.3）。
 *
 * <p><b>规则</b>：{@code gitEmail} 必须已填写、小写归一；<b>当 {@code app.git-identity.enforce-domain=true}
 * 时</b>追加两道域闸——不得命中个人邮箱黑名单、必须 ∈ 行内白名单；最后要求
 * {@code gitEmailVerified=true}。不满足则抛 {@link IdentityUnresolvedException} <b>阻断提交</b>。</p>
 *
 * <p><b>v1.3：邮箱域校验改为可配置开关，默认关闭</b>（{@link GitIdentityConfig#isEnforceDomain()}）。
 * 原因是本期为<b>内网统一后缀部署</b>：人人同域，域校验不产生价值、只产生摩擦（实测有同事因域被拦
 * 存不进 Git 身份）。关闭时跳过黑名单 + 白名单两道闸，<b>但保留</b>「gitEmail 必填」、
 * 「{@code gitEmailVerified}」与「全局唯一」。开启时与改造前逐字一致。</p>
 *
 * <p><b>开关不改变身份口径</b>：无论域校验开或关，平台都不验证「提交人是谁」——身份仍是 A1「自述」。
 * 域校验从来只是「配置写对了没有」，不是身份证明。</p>
 *
 * <p>另追加 GitLab 用户映射校验（{@code GET /users?search={email}}，R3，不受本开关影响）。</p>
 */
@Component
public class GitIdentityValidator {

    private final GitIdentityConfig config;
    private final UserRepository userRepository;
    private final GitLabSyncService gitLabSyncService;

    public GitIdentityValidator(GitIdentityConfig config,
                                UserRepository userRepository,
                                GitLabSyncService gitLabSyncService) {
        this.config = config;
        this.userRepository = userRepository;
        this.gitLabSyncService = gitLabSyncService;
    }

    /** 邮箱小写归一。 */
    public String normalize(String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }

    /** 取邮箱域名（{@code @} 之后，小写；非法返回 null）。 */
    public String domainOf(String email) {
        String e = normalize(email);
        if (e == null) {
            return null;
        }
        int at = e.lastIndexOf('@');
        if (at < 0 || at == e.length() - 1) {
            return null;
        }
        return e.substring(at + 1);
    }

    /**
     * 邮箱域是否命中白名单（<b>后缀匹配</b>，多后缀）。
     *
     * <p><b>为什么是后缀而不是全等</b>：内网有多个统一后缀（{@code abc-bank.com}、
     * {@code mail.abc-bank.com}），逐个全列既啰嗦又容易漏。规则写成「等于条目或以其为后缀」：
     * 条目 {@code abc-bank.com} 命中 {@code a@abc-bank.com}，也命中 {@code a@mail.abc-bank.com}；
     * 但<b>不会</b>命中 {@code a@notabc-bank.com}（必须先有一个点，避免「后缀」变成「子串」）。</p>
     *
     * <p><b>空白名单 = 不允许任何域</b>（不是全部放行）：开关开着却没配后缀是<b>配置错误</b>，
     * 按 fail-closed 处理，启动时会 {@code log.warn} 一次（见 {@code IdentityConfigService}）。</p>
     *
     * @param email 邮箱（大小写不敏感；条目已由 {@code allowedDomainList()} 归一化为小写、无前导 {@code @}）
     * @return 是否命中
     */
    public boolean isDomainAllowed(String email) {
        String domain = domainOf(email);
        if (domain == null) {
            return false;
        }
        List<String> allowed = config.allowedDomainList();
        if (allowed.isEmpty()) {
            return false;
        }
        for (String entry : allowed) {
            if (entry.isEmpty()) {
                continue;
            }
            if (domain.equals(entry) || domain.endsWith("." + entry)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 邮箱域校验是否开启（唯一读取点）。
     *
     * <p>所有需要「跳过域闸」的地方都调这个，而不是各自去读 {@code GitIdentityConfig}
     * ——同一件事只留一个入口，改口径时才不会漏改一路。</p>
     *
     * @return {@code true} = 按四道闸校验；{@code false}（默认）= 跳过域相关的两道闸
     */
    public boolean isDomainCheckEnforced() {
        return config.isEnforceDomain();
    }

    /** 域是否命中个人邮箱黑名单。 */
    public boolean isBlockedDomain(String email) {
        String domain = domainOf(email);
        return domain != null && config.blockedDomainList().contains(domain);
    }

    /** 非抛异常的校验结果（用于列表展示/预览）。 */
    public ValidationResult check(User user) {
        if (user == null) {
            return new ValidationResult(false, IdentityCheckResult.NOT_MAINTAINED, "牵头人不存在");
        }
        if (isBlank(user.getGitName()) || isBlank(user.getGitEmail())) {
            return new ValidationResult(false, IdentityCheckResult.NOT_MAINTAINED,
                    "请先为牵头人维护 Git 身份（gitName/gitEmail）");
        }
        // 域相关两道闸：仅在开关开启时执行（默认关闭，见类注释）。
        // 关闭时**不跳过**下面两道——空字段（上面已判）与 gitEmailVerified 是必填类规则，
        // 与「域」无关，关域校验时把它们一起关掉是过度放权。
        if (isDomainCheckEnforced()) {
            if (isBlockedDomain(user.getGitEmail())) {
                return new ValidationResult(false, IdentityCheckResult.NOT_MAINTAINED,
                        "禁止使用个人邮箱域：" + domainOf(user.getGitEmail()) + "（PRD §4L.3 V3）");
            }
            if (!isDomainAllowed(user.getGitEmail())) {
                return new ValidationResult(false, IdentityCheckResult.NOT_MAINTAINED,
                        "邮箱域不在白名单：" + domainOf(user.getGitEmail())
                                + "（允许：" + config.allowedDomainList() + "，PRD §4L.3 V2）");
            }
        }
        // 强校验：gitEmailVerified 必须为 true（不可跳过、不可配置关闭）
        if (!Boolean.TRUE.equals(user.getGitEmailVerified())) {
            return new ValidationResult(false, IdentityCheckResult.NOT_MAINTAINED,
                    "邮箱未标记为已验证（gitEmailVerified=false），请先完成邮箱校验");
        }
        return new ValidationResult(true, IdentityCheckResult.OK, "校验通过");
    }

    /**
     * 强校验（抛异常版）：不通过则抛 {@link IdentityUnresolvedException} 阻断提交。
     *
     * @param user 牵头人
     */
    public void validateOrThrow(User user) {
        ValidationResult r = check(user);
        if (!r.ok()) {
            throw new IdentityUnresolvedException(r.checkResult(), r.reason());
        }
    }

    /**
     * 牵头人是否可提交（域 + verified 通过，含 GitLab 邮箱映射校验）。
     *
     * <p>GitLab 映射校验（R3）：调 {@code GET /users?search={email}}；Mock 模式返回已注册。</p>
     *
     * @param user   牵头人
     * @param repoId 目标仓库（用于解析 GitLab projectRef/token；可空）
     */
    public void validateOrThrow(User user, Long repoId) {
        validateOrThrow(user);
        if (!config.isVerifyRegistered()) {
            return;
        }
        String email = normalize(user.getGitEmail());
        if (!gitLabSyncService.isEmailRegistered(email, repoId)) {
            throw new IdentityUnresolvedException(IdentityCheckResult.NOT_MAINTAINED,
                    "邮箱未注册为 GitLab 用户：" + email + "，请先完成 GitLab 账号注册/邮箱绑定（R3）");
        }
    }

    /** 邮箱是否已注册为 GitLab 用户（Mock 模式返回 true）。 */
    public boolean isEmailRegistered(String email, Long repoId) {
        return gitLabSyncService.isEmailRegistered(normalize(email), repoId);
    }

    /** gitEmail 全局唯一校验（V4；排除自身）。 */
    public void assertEmailUnique(String email, Long excludeUserId) {
        String e = normalize(email);
        if (e == null || e.isBlank()) {
            return;
        }
        for (User u : userRepository.findAll()) {
            if (excludeUserId != null && excludeUserId.equals(u.getId())) {
                continue;
            }
            if (e.equals(normalize(u.getGitEmail()))) {
                throw BusinessException.conflict("该 Git 邮箱已被其他用户占用（全局唯一）：" + e);
            }
        }
    }

    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /**
     * 校验结果（非抛异常版）。
     *
     * @param ok          是否通过
     * @param checkResult 校验结论枚举
     * @param reason      不通过原因
     */
    public record ValidationResult(boolean ok, IdentityCheckResult checkResult, String reason) {
    }
}
