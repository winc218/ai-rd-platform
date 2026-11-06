package com.bank.aird.dto.identity;

import com.bank.aird.entity.User;
import com.bank.aird.service.identity.GitIdentityValidator;

/**
 * 用户 Git 身份视图（对齐 07 §21.1 接口 45 / PRD §4L.3）。
 */
public record GitIdentityVO(
        Long userId,
        String username,
        String name,
        String gitName,
        String gitEmail,
        Boolean gitEmailVerified,
        String gitAccountRef,
        String domain,
        boolean valid,
        String reason) {

    public static GitIdentityVO of(User user, GitIdentityValidator validator) {
        GitIdentityValidator.ValidationResult r = validator.check(user);
        return new GitIdentityVO(user.getId(), user.getUsername(), user.getName(), user.getGitName(),
                user.getGitEmail(), user.getGitEmailVerified(), user.getGitAccountRef(),
                validator.domainOf(user.getGitEmail()), r.ok(), r.reason());
    }
}
