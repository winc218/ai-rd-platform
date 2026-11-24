package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.GitIdentityConfig;
import com.bank.aird.dto.identity.GitIdentityUpdateRequest;
import com.bank.aird.entity.User;
import com.bank.aird.enums.LeaderGitState;
import com.bank.aird.repository.UserRepository;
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
 * <b>开关关闭时</b>（v1.3 默认）：邮箱域不再是保存门槛。
 *
 * <p>本类<b>不显式设开关</b>——它验的就是「默认值」这一件事。所以把
 * {@code app.git-identity.enforce-domain} 的默认值改成 true，这类用例必须红
 * （这正是变异自证的落点）。</p>
 *
 * <p>关闭后仍然成立的几条（同一个类里一起钉住，防「顺手全关」）：gitEmail 必填、
 * {@code gitEmailVerified}、全局唯一性。</p>
 */
@SpringBootTest
@Transactional
class GitIdentityDomainSwitchOffTest {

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

    private User user(String name) {
        User u = new User();
        u.setId(idGenerator.nextId());
        u.setUsername("domain-switch-" + idGenerator.nextId());
        u.setPasswordHash("x");
        u.setName(name);
        u.setRole("DEVELOPER");
        u.setActive(true);
        u.setCreatedAt(Instant.now());
        u.setUpdatedAt(Instant.now());
        return userRepository.save(u);
    }

    // ---------- 判据 1：黑名单域能存进去，且存成功即 verified ----------

    @Test
    void personalEmailCanBeSavedAndCheckPassesWhenDomainCheckOff() {
        // 两处默认值都要钉：Spring Bean（来自 application.yml 的 ${GIT_IDENTITY_ENFORCE_DOMAIN:false}）
        // 与字段初始值（不走 Spring 的纯单元场景）。任一处漂成 true，这里先红。
        assertFalse(new GitIdentityConfig().isEnforceDomain(), "开关的字段默认值必须是 false");
        assertFalse(gitIdentityConfig.isEnforceDomain(),
                "本类验的是「默认关闭」，Bean 上必须已经是关的（yml 默认被改成 true 时这条先红）");

        User u = user("张三");
        gitIdentityService.update(u.getId(), new GitIdentityUpdateRequest("张三", PERSONAL_EMAIL, null), null);

        User saved = userRepository.findById(u.getId()).orElseThrow();
        assertEquals(PERSONAL_EMAIL, saved.getGitEmail(), "关闭域校验后个人邮箱域应能保存");
        assertEquals(Boolean.TRUE, saved.getGitEmailVerified(), "保存成功即置已验证（与域无关的那条规则不变）");
        assertTrue(validator.check(saved).ok(),
                "check() 也不应再因域阻断：" + validator.check(saved).reason());
        // 空字段仍然必填
        User nobody = user("李四");
        assertFalse(validator.check(nobody).ok(), "gitEmail 为空时仍然不通过（必填没被关掉）");
    }

    // ---------- 判据 2：界面上不该出现「域不合规」 ----------

    @Test
    void leaderGitIdentityShowsOkForPersonalEmailWhenDomainCheckOff() {
        User u = user("王五");
        u.setGitName("王五");
        u.setGitEmail(PERSONAL_EMAIL);
        u.setGitEmailVerified(true);
        userRepository.save(u);

        var git = resolver.resolve(userRepository.findById(u.getId()).orElseThrow());

        assertEquals(LeaderGitState.OK, git.state(),
                "关闭域校验后，历史「域不合规」的用户必须回到 OK——否则会留一个永远修不掉的标签");
        // 事实层仍如实记录（是不是白名单成员），只是不再据此判定
        assertFalse(git.domainAllowed(), "事实层仍应如实反映「不在白名单」，判定层才受开关影响");
        // 但文案必须点明"这次没校验域"：OK 的默认文案是"邮箱域在白名单内且已验证"，
        // 域阀门关着时那句话是假话——不用一个通过的标记去覆盖一件没查过的事。
        //
        // 这里**故意用整句相等**而不是 contains：这段文案是默认配置下**所有**牵头人都看到的
        // tooltip，它承载两条铁律——①本次没校验域 ②平台只校验配置、不验证提交人身份。
        // 用 contains 只能守住其中被点名的半句；QA 实测过：把②整句删掉，全量仍然全绿。
        // 整句相等会让"改词"也必须改测试，这正是用户可见契约该有的摩擦。
        assertEquals("邮箱已填写并已验证。域校验已关闭（app.git-identity.enforce-domain=false），"
                        + "本次未校验邮箱域 —— 平台只校验配置，不验证提交人身份。",
                git.hint(),
                "关闭态的 OK 文案是默认配置下唯一可见的那条，两条铁律缺一不可");
        assertTrue(git.hint().contains("未校验邮箱域"), "半句也不能少：" + git.hint());
        assertTrue(git.hint().contains("不验证提交人身份"), "铁律句不能省：" + git.hint());
    }

    // ---------- 判据 2b：关闭态的判定顺序（未验证仍要拦住） ----------

    /**
     * 关闭域校验只挪动「域」这一档，**不挪动其它三档的顺序**：
     * 已填邮箱但未标记已验证 → {@code EMAIL_UNVERIFIED}，不是 {@code OK}。
     *
     * <p>这条防的是"顺序被改"：把 {@code !emailVerified} 这一支挪到 OK 之后（或删掉），
     * 关闭态下"填了就算过"，而"Git 身份能不能用"这件事就从"配置是否齐备"退化成"填没填"。
     * 现在代码是对的，但在此之前**没有任何断言**钉住这个顺序。</p>
     */
    @Test
    void personalEmailUnverifiedStaysEmailUnverifiedWhenDomainCheckOff() {
        User u = user("赵六");
        u.setGitName("赵六");
        u.setGitEmail(PERSONAL_EMAIL);
        u.setGitEmailVerified(false);
        userRepository.save(u);

        var git = resolver.resolve(userRepository.findById(u.getId()).orElseThrow());

        assertEquals(LeaderGitState.EMAIL_UNVERIFIED, git.state(),
                "域校验关着 ≠ 验证也免了：邮箱未标记已验证就必须停在 EMAIL_UNVERIFIED");
        assertFalse(git.domainAllowed(), "事实层仍如实反映不在白名单");
    }

    // ---------- 判据 4（关闭侧）：唯一性没被误关 ----------

    @Test
    void duplicateEmailStillRejectedWhenDomainCheckOff() {
        User first = user("甲");
        gitIdentityService.update(first.getId(), new GitIdentityUpdateRequest("甲", PERSONAL_EMAIL, null), null);

        User second = user("乙");
        BusinessException e = assertThrows(BusinessException.class, () -> gitIdentityService.update(
                second.getId(), new GitIdentityUpdateRequest("乙", PERSONAL_EMAIL, null), null));

        assertTrue(e.getMessage().contains("占用") || e.getMessage().contains("唯一"),
                "全局唯一是防串号，与域无关，任何开关下都必须拦：" + e.getMessage());
    }

    // ---------- 判据 5（关闭侧）：必填没被误关 ----------

    @Test
    void blankEmailStillNotUsableWhenDomainCheckOff() {
        User u = user("丙");
        u.setGitName("丙");
        userRepository.save(u);

        assertFalse(validator.check(userRepository.findById(u.getId()).orElseThrow()).ok(),
                "gitName 有、gitEmail 空 → 仍然不通过");
        assertEquals(LeaderGitState.NOT_MAINTAINED,
                resolver.resolve(userRepository.findById(u.getId()).orElseThrow()).state());
        assertThrows(com.bank.aird.service.identity.IdentityUnresolvedException.class,
                () -> validator.validateOrThrow(userRepository.findById(u.getId()).orElseThrow()),
                "空邮箱在代码生成前必须阻断（与域无关）");
    }
}
