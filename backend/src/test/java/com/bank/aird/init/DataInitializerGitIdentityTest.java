package com.bank.aird.init;

import com.bank.aird.entity.User;
import com.bank.aird.repository.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 演示用户 Git 身份「幂等补齐」的三条不可回退口径
 * （对应 {@link DataInitializer#seedDemoUserGitIdentitiesIfAbsent()}）。
 *
 * <p>这段逻辑每次启动都会跑，一旦回退成「有值也覆盖」，就会把人在「用户与权限」里维护过的
 * Git 身份（作者姓名 / 企业邮箱）静默改回演示值 —— 提交身份错乱不会报错，只会以错误的人提交代码，
 * 因此必须用测试钉住。三条口径：</p>
 * <ol>
 *   <li><b>空值补齐</b>：gitName/gitEmail 为空 → 按演示账号补齐，且 email 一并置 verified；</li>
 *   <li><b>非空不覆盖</b>：已有 gitName/gitEmail（含人工改过的值）→ 一字不改；
 *       已有 email 但 verified=false 也不代改（那是一次未完成的人工校验）；</li>
 *   <li><b>邮箱被占用时跳过</b>：目标邮箱已被其他用户占用 → 跳过该用户并告警，
 *       <b>绝不抛异常导致启动失败</b>，也不改写占用者的邮箱。</li>
 * </ol>
 *
 * <p>被测方法是 private（不希望为测试放宽可见性），因此用 {@link ReflectionTestUtils} 直接调用；
 * {@link AopTestUtils#getTargetObject(Object)} 用于穿透可能的 CGLIB 代理。</p>
 */
@SpringBootTest
@Transactional
class DataInitializerGitIdentityTest {

    /** 与 {@code DataInitializer.DEMO_USERNAMES} 一致的演示账号（此处只用到其中三个）。 */
    private static final String DEMO_USER_DEV = "dev";
    private static final String DEMO_USER_REQM = "reqm";
    private static final String DEMO_USER_QA = "qa";

    /** 与 {@code DataInitializer.DEMO_GIT_EMAIL_DOMAIN}（abc-bank.com）拼接后的目标邮箱。 */
    private static final String OCCUPIED_EMAIL = "reqm@abc-bank.com";

    @Autowired
    private DataInitializer dataInitializer;
    @Autowired
    private UserRepository userRepository;
    @PersistenceContext
    private EntityManager entityManager;

    /** 执行一次「补齐」并强制走 DB 往返，保证断言读到的不是持久化上下文里的旧实例。 */
    private void runGitIdentitySeed() {
        DataInitializer target = AopTestUtils.getTargetObject(dataInitializer);
        ReflectionTestUtils.invokeMethod(target, "seedDemoUserGitIdentitiesIfAbsent");
        entityManager.flush();
        entityManager.clear();
    }

    /** 重新从库里读用户（跳过一级缓存）。 */
    private User reload(String username) {
        User user = userRepository.findByUsername(username).orElse(null);
        assertNotNull(user, "演示账号不存在，无法验证幂等补齐：" + username);
        return user;
    }

    @Test
    @DisplayName("空值补齐：gitName 补为中文姓名，gitEmail 补齐并置 verified=true")
    void fillsBlankGitIdentity() {
        User dev = reload(DEMO_USER_DEV);
        String realName = dev.getName();
        dev.setGitName(null);
        dev.setGitEmail(null);
        dev.setGitEmailVerified(false);
        userRepository.saveAndFlush(dev);
        entityManager.clear();

        runGitIdentitySeed();

        User after = reload(DEMO_USER_DEV);
        assertEquals(realName, after.getGitName(),
                "gitName 应补为中文姓名（User.name），而不是账号名");
        assertNotNull(after.getGitEmail(), "gitEmail 为空时应被补齐，否则 ⑤ 提交身份仍是三级皆空");
        assertTrue(after.getGitEmail().startsWith(DEMO_USER_DEV + "@"),
                "gitEmail 应按「账号@演示域」补齐：" + after.getGitEmail());
        assertTrue(Boolean.TRUE.equals(after.getGitEmailVerified()),
                "本次填入的邮箱恒在白名单域内 → 应与「域校验通过即置 verified」口径一致置 true");
    }

    @Test
    @DisplayName("非空不覆盖：人工维护过的 gitName/gitEmail 一字不改，verified=false 也不代改")
    void doesNotOverwriteManualGitIdentity() {
        User dev = reload(DEMO_USER_DEV);
        dev.setGitName("张开发（人工维护）");
        dev.setGitEmail("manual.dev@abc-bank.com");
        dev.setGitEmailVerified(false);
        userRepository.saveAndFlush(dev);
        entityManager.clear();

        runGitIdentitySeed();

        User after = reload(DEMO_USER_DEV);
        assertEquals("张开发（人工维护）", after.getGitName(),
                "已有 gitName 不得被演示值覆盖（人的维护成果优先）");
        assertEquals("manual.dev@abc-bank.com", after.getGitEmail(),
                "已有 gitEmail 不得被演示值覆盖");
        assertFalse(Boolean.TRUE.equals(after.getGitEmailVerified()),
                "已有 gitEmail 且 verified=false 属未完成的人工校验，种子不得代改为 true");
    }

    @Test
    @DisplayName("邮箱被占用：跳过补齐且不抛异常，占用者邮箱不受影响")
    void skipsOccupiedEmailWithoutFailing() {
        // ① 先腾出 reqm 的邮箱（先清空再让别人占用，避免唯一约束冲突）
        User reqm = reload(DEMO_USER_REQM);
        String reqmName = reqm.getName();
        reqm.setGitName(null);
        reqm.setGitEmail(null);
        reqm.setGitEmailVerified(false);
        userRepository.saveAndFlush(reqm);
        entityManager.clear();

        // ② 目标邮箱被另一个用户（qa）占用
        //    OCCUPIED_EMAIL 必须与 seed 生成的目标邮箱逐字一致：初始化为
        //    「账号@DataInitializer.DEMO_GIT_EMAIL_DOMAIN」，该常量固定为 abc-bank.com
        //    （须落在 app.git-identity.allowed-domains 白名单内）。
        User qa = reload(DEMO_USER_QA);
        qa.setGitEmail(OCCUPIED_EMAIL);
        userRepository.saveAndFlush(qa);
        entityManager.clear();

        // ③ 补齐过程不得因唯一约束抛异常（否则每次启动都会失败）
        assertDoesNotThrow(this::runGitIdentitySeed,
                "目标邮箱被占用时必须「跳过 + 告警」，绝不能抛异常导致启动失败");

        User after = reload(DEMO_USER_REQM);
        assertNull(after.getGitEmail(), "目标邮箱已被占用 → 该用户的 gitEmail 保持为空（跳过）");
        assertEquals(reqmName, after.getGitName(), "gitName 与邮箱相互独立：邮箱跳过不影响姓名补齐");
        assertFalse(Boolean.TRUE.equals(after.getGitEmailVerified()),
                "没有真正填入 gitEmail 时不得把 verified 置 true");
        assertEquals(OCCUPIED_EMAIL, reload(DEMO_USER_QA).getGitEmail(), "占用者的邮箱不得被改写");
    }
}
