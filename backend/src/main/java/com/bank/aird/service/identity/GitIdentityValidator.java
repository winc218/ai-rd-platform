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
 * Git 身份校验器（<b>CE 下邮箱域强校验 = 平台侧唯一防线</b>，对齐 07 §16.2 / §16.7.3 / PRD §4L.3）。
 *
 * <p><b>强校验规则</b>：{@code gitEmail} 必须 ∈ 行内真实域白名单、且小写归一后比对、且
 * {@code gitEmailVerified=true}；否则抛 {@link IdentityUnresolvedException} <b>阻断提交</b>。
 * 校验<b>不可跳过、不可配置关闭</b>。追加 GitLab 用户映射校验（{@code GET /users?search={email}}，R3）。</p>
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

    /** 域是否在允许白名单（多域）。 */
    public boolean isDomainAllowed(String email) {
        String domain = domainOf(email);
        if (domain == null) {
            return false;
        }
        List<String> allowed = config.allowedDomainList();
        return !allowed.isEmpty() && allowed.contains(domain);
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
        if (isBlockedDomain(user.getGitEmail())) {
            return new ValidationResult(false, IdentityCheckResult.NOT_MAINTAINED,
                    "禁止使用个人邮箱域：" + domainOf(user.getGitEmail()) + "（PRD §4L.3 V3）");
        }
        if (!isDomainAllowed(user.getGitEmail())) {
            return new ValidationResult(false, IdentityCheckResult.NOT_MAINTAINED,
                    "邮箱域不在白名单：" + domainOf(user.getGitEmail())
                            + "（允许：" + config.allowedDomainList() + "，PRD §4L.3 V2）");
        }
        // 强校验：gitEmailVerified 必须为 true（不可跳过、不可配置关闭）
        if (!Boolean.TRUE.equals(user.getGitEmailVerified())) {
            return new ValidationResult(false, IdentityCheckResult.NOT_MAINTAINED,
                    "邮箱域校验未通过（gitEmailVerified=false），请先完成邮箱域校验");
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
