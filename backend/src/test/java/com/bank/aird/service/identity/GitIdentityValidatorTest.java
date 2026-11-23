package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitIdentityConfig;
import com.bank.aird.entity.User;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.GitLabSyncService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * GitIdentityValidator：域白名单通过/拒绝、gitEmailVerified=false 拒绝、大小写归一、未注册邮箱处理、唯一性。
 *
 * <p>纯单元测试（Mockito），不依赖 Spring 上下文。</p>
 */
class GitIdentityValidatorTest {

    private GitIdentityConfig config() {
        GitIdentityConfig c = new GitIdentityConfig();
        c.setAllowedDomains("abc-bank.com,bank.com");
        c.setBlockedDomains("gmail.com,qq.com,163.com");
        // 这一类守的是「开启域校验」时的四道闸语义（默认关闭后仍需可验证）
        c.setEnforceDomain(true);
        return c;
    }

    private GitIdentityValidator validator(GitIdentityConfig cfg, UserRepository ur, GitLabSyncService gs) {
        return new GitIdentityValidator(cfg, ur, gs);
    }

    private User user(String name, String email, boolean verified) {
        User u = new User();
        u.setId(1L);
        u.setGitName(name);
        u.setGitEmail(email);
        u.setGitEmailVerified(verified);
        return u;
    }

    @Test
    void normalizeIsLowercasedAndTrimmed() {
        GitIdentityValidator v = validator(config(), mock(UserRepository.class), mock(GitLabSyncService.class));
        assertEquals("zhang.san@abc-bank.com", v.normalize("  Zhang.San@ABC-Bank.COM "));
        assertEquals("abc-bank.com", v.domainOf("  Zhang.San@ABC-Bank.COM "));
    }

    @Test
    void domainWhitelistCaseInsensitivePass() {
        GitIdentityValidator v = validator(config(), mock(UserRepository.class), mock(GitLabSyncService.class));
        assertTrue(v.isDomainAllowed("ZHANG@ABC-BANK.COM"), "白名单域比对应大小写归一");
        assertTrue(v.isDomainAllowed("li@bank.com"));
        assertFalse(v.isDomainAllowed("li@other.com"));
    }

    @Test
    void personalEmailDomainRejected() {
        GitIdentityValidator v = validator(config(), mock(UserRepository.class), mock(GitLabSyncService.class));
        assertTrue(v.isBlockedDomain("someone@gmail.com"));
        GitIdentityValidator.ValidationResult r = v.check(user("张三", "someone@gmail.com", true));
        assertFalse(r.ok());
        assertTrue(r.reason().contains("个人邮箱"));
    }

    @Test
    void nonWhitelistDomainRejected() {
        GitIdentityValidator v = validator(config(), mock(UserRepository.class), mock(GitLabSyncService.class));
        GitIdentityValidator.ValidationResult r = v.check(user("张三", "zhang@unknown.com", true));
        assertFalse(r.ok());
        assertTrue(r.reason().contains("不在白名单"));
    }

    @Test
    void notVerifiedIsRejected() {
        GitIdentityValidator v = validator(config(), mock(UserRepository.class), mock(GitLabSyncService.class));
        GitIdentityValidator.ValidationResult r = v.check(user("张三", "zhang.san@abc-bank.com", false));
        assertFalse(r.ok(), "gitEmailVerified=false 必须拒绝（强校验、不可跳过）");
        assertThrows(IdentityUnresolvedException.class,
                () -> v.validateOrThrow(user("张三", "zhang.san@abc-bank.com", false)));
    }

    @Test
    void missingGitIdentityRejected() {
        GitIdentityValidator v = validator(config(), mock(UserRepository.class), mock(GitLabSyncService.class));
        GitIdentityValidator.ValidationResult r = v.check(user(null, null, false));
        assertFalse(r.ok());
        assertTrue(r.reason().contains("维护 Git 身份"));
    }

    @Test
    void validIdentityPass() {
        GitIdentityValidator v = validator(config(), mock(UserRepository.class), mock(GitLabSyncService.class));
        GitIdentityValidator.ValidationResult r = v.check(user("张三", "Zhang.San@abc-bank.com", true));
        assertTrue(r.ok(), "合法企业邮箱 + verified → 通过");
        v.validateOrThrow(user("张三", "Zhang.San@abc-bank.com", true));
    }

    @Test
    void unregisteredEmailRejected() {
        GitLabSyncService gs = mock(GitLabSyncService.class);
        when(gs.isEmailRegistered(eq("zhang.san@abc-bank.com"), any())).thenReturn(false);
        GitIdentityValidator v = validator(config(), mock(UserRepository.class), gs);
        assertThrows(IdentityUnresolvedException.class,
                () -> v.validateOrThrow(user("张三", "zhang.san@abc-bank.com", true), 10L),
                "未注册为 GitLab 用户 → 阻断（R3）");
    }

    @Test
    void registeredEmailPasses() {
        GitLabSyncService gs = mock(GitLabSyncService.class);
        when(gs.isEmailRegistered(anyString(), any())).thenReturn(true);
        GitIdentityValidator v = validator(config(), mock(UserRepository.class), gs);
        v.validateOrThrow(user("张三", "zhang.san@abc-bank.com", true), 10L);
    }

    /**
     * 关闭域校验（v1.3 默认）：黑名单/白名单两道闸被跳过，**但**「必填」与「已验证」照旧。
     */
    @Test
    void domainGatesSkippedWhenSwitchOff() {
        GitIdentityConfig cfg = config();
        cfg.setEnforceDomain(false);
        GitIdentityValidator v = validator(cfg, mock(UserRepository.class), mock(GitLabSyncService.class));

        GitIdentityValidator.ValidationResult personal = v.check(user("张三", "someone@gmail.com", true));
        assertTrue(personal.ok(), "关闭域校验后个人邮箱域不再阻断：" + personal.reason());
        GitIdentityValidator.ValidationResult outside = v.check(user("张三", "zhang@unknown.com", true));
        assertTrue(outside.ok(), "关闭域校验后非白名单域不再阻断：" + outside.reason());

        // 必填与已验证不随开关关闭
        assertFalse(v.check(user("张三", null, true)).ok(), "gitEmail 必填仍然生效");
        assertFalse(v.check(user("张三", "someone@gmail.com", false)).ok(),
                "gitEmailVerified=false 仍然阻断（它属于「已验证」，与域无关）");
    }

    @Test
    void emailUniquenessAssert() {
        UserRepository ur = mock(UserRepository.class);
        User existing = new User();
        existing.setId(2L);
        existing.setGitEmail("zhang.san@abc-bank.com");
        when(ur.findAll()).thenReturn(List.of(existing));
        GitIdentityValidator v = validator(config(), ur, mock(GitLabSyncService.class));
        assertThrows(BusinessException.class,
                () -> v.assertEmailUnique("zhang.san@abc-bank.com", 1L),
                "gitEmail 全局唯一（V4）");
        // 排除自身 → 不抛
        v.assertEmailUnique("zhang.san@abc-bank.com", 2L);
    }
}
