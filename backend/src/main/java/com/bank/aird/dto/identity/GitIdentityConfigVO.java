package com.bank.aird.dto.identity;

import com.bank.aird.config.GitIdentityConfig;

import java.util.List;

/**
 * Git 身份配置视图（邮箱域白/黑名单，对齐 07 §21.1 接口 48 / PRD §4L.3 V2/V3）。
 */
public record GitIdentityConfigVO(
        List<String> allowedDomains,
        List<String> blockedDomains,
        boolean requireVerified) {

    public static GitIdentityConfigVO of(GitIdentityConfig c) {
        return new GitIdentityConfigVO(c.allowedDomainList(), c.blockedDomainList(), c.isRequireVerified());
    }
}
