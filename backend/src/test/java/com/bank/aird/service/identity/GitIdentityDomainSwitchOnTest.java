package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.GitIdentityConfig;
import com.bank.aird.dto.identity.GitIdentityUpdateRequest;
import com.bank.aird.entity.User;
import com.bank.aird.enums.LeaderGitState;
import com.bank.aird.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>开关打开时</b>：与改造前逐字一致（四道闸）。
 *
 * <p><b>这个类存在的意义是证明「开关真的起作用，而不是把代码删了」</b>：
 * 默认关闭很容易变成「域校验被悄悄删除」——那时本类会红，而关闭侧的用例照样绿。</p>
 *
 * <p>开关是进程内单例 Bean，{@code @AfterEach} 必须还原，否则污染同上下文的其它用例。</p>
 */
@SpringBootTest
@Transactional
class GitIdentityDomainSwitchOnTest {

    private static final String PERSONAL_EMAIL = "someone@gmail.com";

    @Autowired
    private GitIdentityConfig gitIdentityConfig;
    @Autowired
    private GitIdentityValidator validator;
    @Autowired
    private UserGitIdentityService gitIdentityService;
    @Autowired
    private LeaderGitIdentityResolver resolver;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private IdGenerator idGenerator;

    private boolean originalEnforceDomain;

    @BeforeEach
    void enableDomainCheck() {
        originalEnforceDomain = gitIdentityConfig.isEnforceDomain();
        gitIdentityConfig.setEnforceDomain(true);
    }

    @AfterEach
    void restoreDomainCheck() {
        gitIdentityConfig.setEnforceDomain(originalEnforceDomain);
    }

    private User user(String name) {
        User u = new User();
        u.setId(idGenerator.nextId());
        u.setUsername("domain-switch-on-" + idGenerator.nextId());
        u.setPasswordHash("x");
        u.setName(name);
        u.setRole("DEVELOPER");
        u.setActive(true);
        u.setCreatedAt(Instant.now());
        u.setUpdatedAt(Instant.now());
        return userRepository.save(u);
    }

    // ---------- 判据 5：开启态的 OK 文案不得带「关闭」字样 ----------

    /**
     * 反向控制：开关打开时，OK 的 hint 必须回到「域在白名单内且已验证」，
     * <b>不得</b>出现「域校验已关闭」。
     *
     * <p>只测关闭侧会出现这句话是不够的——那样把这句话写死成无条件拼接也能全绿，
     * 而开启态就会变成「验证过了，同时又说没校验」，两句话互相抵消。</p>
     */
    @Test
    @DisplayName("反向控制：开关打开时不得出现「域校验已关闭」（否则两句互相抵消）")
    void okHintDoesNotClaimDomainCheckIsOffWhenSwitchOn() {
        User u = user("李四");
        u.setGitName("李四");
        u.setGitEmail("lisi@abc-bank.com");
        u.setGitEmailVerified(true);
        userRepository.save(u);

        var git = resolver.resolve(userRepository.findById(u.getId()).orElseThrow());

        assertEquals(LeaderGitState.OK, git.state(), "白名单内且已验证 → OK");
        assertTrue(git.domainAllowed(), "事实层：在白名单内");
        assertFalse(git.hint().contains("域校验已关闭"),
                "开启态不得出现「关闭」字样，否则两句话互相抵消：state=" + git.state()
                        + " domainAllowed=" + git.domainAllowed()
                        + " enforced=" + validator.isDomainCheckEnforced()
                        + " hint=" + git.hint());
    }

    // ---------- 判据 3：保存被拒 400 / check 抛 / 界面显示域不合规 ----------

    @Test
    @DisplayName("判据：开启态个人邮箱保存被拒 400，且不落库")
    void personalEmailSaveIsRejectedWith400WhenDomainCheckOn() {
        User u = user("张三");

        BusinessException e = assertThrows(BusinessException.class, () -> gitIdentityService.update(
                u.getId(), new GitIdentityUpdateRequest("张三", PERSONAL_EMAIL, null), null));

        assertEquals(400, e.getCode(), "开启时保存必须被拒（与改造前一致）");
        assertTrue(e.getMessage().contains("个人邮箱") || e.getMessage().contains("白名单"),
                "错误信息要指向域：" + e.getMessage());
        assertTrue(userRepository.findById(u.getId()).orElseThrow().getGitEmail() == null,
                "被拒时不得把邮箱写进去");
    }

    @Test
    @DisplayName("判据：开启态 check 抛 IdentityUnresolved、界面显示「域不合规」")
    void checkThrowsAndLeaderShowsDomainNotAllowedWhenDomainCheckOn() {
        User u = user("李四");
        u.setGitName("李四");
        u.setGitEmail(PERSONAL_EMAIL);      // 模拟历史数据（绕过保存路径直接落库）
        u.setGitEmailVerified(true);
        userRepository.save(u);

        assertTrue(!validator.check(u).ok(), "开启时 check 必须拦住个人邮箱域");
        assertThrows(IdentityUnresolvedException.class, () -> validator.validateOrThrow(u),
                "开启时阻断代码生成");
        assertEquals(LeaderGitState.DOMAIN_NOT_ALLOWED, resolver.resolve(u).state(),
                "开启时界面必须显示「域不合规」——这正是关闭时不能出现的那个态");
    }

    // ---------- 判据 4（开启侧）：唯一性照旧 ----------

    @Test
    @DisplayName("判据：唯一性在开启态照旧（诊断用 contains）")
    void duplicateEmailStillRejectedWhenDomainCheckOn() {
        User first = user("甲");
        first.setGitName("甲");
        first.setGitEmail("a1@abc-bank.com");
        first.setGitEmailVerified(true);
        userRepository.save(first);

        User second = user("乙");
        BusinessException e = assertThrows(BusinessException.class, () -> gitIdentityService.update(
                second.getId(), new GitIdentityUpdateRequest("乙", "a1@abc-bank.com", null), null));

        assertTrue(e.getMessage().contains("占用") || e.getMessage().contains("唯一"),
                "唯一性在任何开关下都要拦：" + e.getMessage());
    }

    // ---------- 判据 5（开启侧）：必填照旧 ----------

    @Test
    @DisplayName("判据：必填在开启态照旧")
    void blankEmailStillNotUsableWhenDomainCheckOn() {
        User u = user("丙");
        u.setGitName("丙");
        userRepository.save(u);

        assertTrue(!validator.check(u).ok(), "gitEmail 为空时仍然不通过");
        assertEquals(LeaderGitState.NOT_MAINTAINED, resolver.resolve(u).state());
    }
}
