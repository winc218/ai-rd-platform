package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.CodeGenConcurrencyConfig;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoLeader;
import com.bank.aird.entity.User;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.enums.IdentityPath;
import com.bank.aird.enums.LeaderSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.repository.RepoLeaderRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GitIdentityResolver：未通过校验时抛异常（核心约束：绝不能放行未校验身份）；通过后产出 author=committer=牵头人。
 */
@SpringBootTest
@Transactional
class GitIdentityResolverTest {

    @Autowired
    private GitIdentityResolver resolver;
    @Autowired
    private GitCredentialService gitCredentialService;
    @Autowired
    private RepoLeaderRepository repoLeaderRepository;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private com.bank.aird.repository.UserRoleRepository userRoleRepository;
    @Autowired
    private CodeGenConcurrencyConfig codeGenConcurrencyConfig;
    @Autowired
    private IdGenerator idGenerator;
    @Autowired
    private org.springframework.context.ApplicationContext applicationContext;

    private IdentityPath originalPath;
    private boolean originalAllowSa;
    private String originalAuthRef;

    @BeforeEach
    void isolateConfig() {
        originalPath = codeGenConcurrencyConfig.getIdentityPath();
        originalAllowSa = codeGenConcurrencyConfig.isAllowServiceAccountImpersonation();
        originalAuthRef = codeGenConcurrencyConfig.getServiceAccountAuthorizationRef();
        // 固定为默认路径A + 未开启特例（隔离其它用例对共享 @Configuration bean 的运行时覆盖）
        codeGenConcurrencyConfig.setIdentityPath(IdentityPath.AUTO_PATH_A);
        codeGenConcurrencyConfig.setAllowServiceAccountImpersonation(false);
        codeGenConcurrencyConfig.setServiceAccountAuthorizationRef("");
    }

    @AfterEach
    void restoreConfig() {
        codeGenConcurrencyConfig.setIdentityPath(originalPath);
        codeGenConcurrencyConfig.setAllowServiceAccountImpersonation(originalAllowSa);
        codeGenConcurrencyConfig.setServiceAccountAuthorizationRef(originalAuthRef);
    }

    private Repo repo() {
        Repo r = new Repo();
        r.setId(idGenerator.nextId());
        r.setName("仓库" + idGenerator.nextId());
        r.setRepoKey("rk-" + idGenerator.nextId());
        r.setGitlabUrl("http://gitlab.intra/x.git");
        r.setResponsibility("职责");
        r.setType(RepoType.BACKEND);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return repoRepository.save(r);
    }

    private User user(String gitName, String gitEmail, boolean verified) {
        User u = new User();
        u.setId(idGenerator.nextId());
        u.setUsername("res-" + idGenerator.nextId());
        u.setPasswordHash("x");
        u.setName(gitName == null ? "无名" : gitName);
        u.setGitName(gitName);
        u.setGitEmail(gitEmail);
        u.setGitEmailVerified(verified);
        u.setRole("DEVELOPER");
        u.setActive(true);
        u.setCreatedAt(Instant.now());
        u.setUpdatedAt(Instant.now());
        return userRepository.save(u);
    }

    private void leader(Long repoId, Long leaderId) {
        RepoLeader l = new RepoLeader();
        l.setId(idGenerator.nextId());
        l.setRepoId(repoId);
        l.setLeaderId(leaderId);
        l.setSource(LeaderSource.REPO);
        l.setManualOverride(true);
        l.setCreatedAt(Instant.now());
        l.setUpdatedAt(Instant.now());
        repoLeaderRepository.save(l);
    }

    @Test
    void noLeaderBlocks() {
        Repo repo = repo();
        assertThrows(IdentityUnresolvedException.class, () -> resolver.resolve(repo.getId(), null));
    }

    @Test
    void notVerifiedIdentityBlocks() {
        Repo repo = repo();
        User leader = user("张三", "zhang.san@abc-bank.com", false);
        leader(repo.getId(), leader.getId());
        IdentityUnresolvedException e = assertThrows(IdentityUnresolvedException.class,
                () -> resolver.resolve(repo.getId(), null), "未通过校验 → 必须阻断");
        assertEquals(com.bank.aird.enums.IdentityCheckResult.NOT_MAINTAINED, e.getCheckResult());
    }

    @Test
    void personalEmailBlocks() {
        // 域校验 v1.3 起默认关闭：这条用例守的是「开启时」的硬拦截，必须显式打开，
        // 否则它会因为 CREDENTIAL_MISSING 之类的别的原因「恰好也抛异常」而假绿。
        com.bank.aird.config.GitIdentityConfig cfg =
                applicationContext.getBean(com.bank.aird.config.GitIdentityConfig.class);
        boolean original = cfg.isEnforceDomain();
        cfg.setEnforceDomain(true);
        try {
            Repo repo = repo();
            User leader = user("李四", "lisi@gmail.com", true);
            leader(repo.getId(), leader.getId());
            IdentityUnresolvedException e = assertThrows(IdentityUnresolvedException.class,
                    () -> resolver.resolve(repo.getId(), null), "个人邮箱硬拦截 → 阻断");
            assertEquals(com.bank.aird.enums.IdentityCheckResult.NOT_MAINTAINED, e.getCheckResult(),
                    "必须是「邮箱域」这一档拦下的，不是别的原因");
        } finally {
            cfg.setEnforceDomain(original);
        }
    }

    @Test
    void missingGitIdentityBlocks() {
        Repo repo = repo();
        User leader = user(null, null, false);
        leader(repo.getId(), leader.getId());
        assertThrows(IdentityUnresolvedException.class, () -> resolver.resolve(repo.getId(), null));
    }

    /**
     * 【P1-7 假话】牵头人是开发人员（有 {@code codegen:run} / {@code codegen:verify-branch}）→
     * 补丁包入口在页面上真的会出现，所以可以说「两条路」。
     *
     * <p>这条是把「有权限」这一支钉住：只测「文案里有导出补丁包」是不够的——那一条在
     * 改前改后都绿，正是本次缺陷没被守住的原因。</p>
     */
    @Test
    void validIdentityWithoutCredentialBlocksFailClosedNoServiceAccountFallback() {
        Repo repo = repo();
        User leader = user("张三", "zhang.san@abc-bank.com", true);
        // 开发人员：V11 授了 codegen:run(89) / codegen:verify-branch(91)
        grantLeaderRole(leader.getId(), 3L);
        leader(repo.getId(), leader.getId());

        // 默认路径A，无凭据且未获特例 → 路径C（半自动，形态1 已上线）→ 仍 fail-closed 阻断
        // （平台绝不代 push，60-3），但文案必须给出两条出路：绑凭据 / 导出补丁包
        IdentityUnresolvedException e = assertThrows(IdentityUnresolvedException.class,
                () -> resolver.resolve(repo.getId(), null),
                "未绑定个人凭据 → 必须阻断（不得静默回落为服务账号代 push）");
        assertEquals(com.bank.aird.enums.IdentityCheckResult.CREDENTIAL_MISSING, e.getCheckResult());
        assertTrue(e.getMessage().contains("绑定"), "异常信息含绑定引导（出路①）");
        // 出路②：不许再说"未实现"——那会把人赶去绕远路，而他此刻就能导出补丁包把活干完
        assertTrue(e.getMessage().contains("导出补丁包"),
                "有权限的牵头人必须看到「导出补丁包」这条路，否则等于宣称路径C 不存在：" + e.getMessage());
        // 甲案：有权限 → 说「两条路」，并给出 ② 这一路
        assertTrue(e.getMessage().contains("②"),
                "有 codegen 权限时必须给出 ② 这一路：" + e.getMessage());
        assertFalse(e.getMessage().contains("未实现"),
                "形态1 已上线，阻断文案里不许再出现「未实现」：" + e.getMessage());
    }

    /**
     * 【P1-7 假话的判据】牵头人没有 {@code codegen:run} / {@code codegen:verify-branch} →
     * 页面上根本没有「导出补丁包」按钮（{@code PatchBundleDownloadCard} 直接 return null，
     * 后端端点也 403），此时再说「② 直接点本任务」就是承诺一个点不到的东西。
     *
     * <p>QA / 业务负责人两个权限都没有（V2 + V11 的 role_menu 里 4/5 号角色没授 89、91），
     * 所以这是<b>可达且常态</b>的一条分支，不是理论边界。</p>
     */
    @Test
    void leaderWithoutCodegenPermissionIsNotPromisedPatchBundle() {
        Repo repo = repo();
        User leader = user("王测试", "wang.ceshi@abc-bank.com", true);
        // QA：V2/V11 均未授 codegen:run(89) / codegen:verify-branch(91)
        grantLeaderRole(leader.getId(), 4L);
        leader(repo.getId(), leader.getId());

        IdentityUnresolvedException e = assertThrows(IdentityUnresolvedException.class,
                () -> resolver.resolve(repo.getId(), null),
                "未绑定个人凭据 → 仍必须阻断");
        assertEquals(com.bank.aird.enums.IdentityCheckResult.CREDENTIAL_MISSING, e.getCheckResult());

        String msg = e.getMessage();
        // ① 这一路必须还在：绑凭据本身对任何人都是可做的
        assertTrue(msg.contains("绑定"), "出路①（绑凭据）对所有人成立，必须保留：" + msg);
        // ② 这一路不许出现：按钮不在页面上
        assertFalse(msg.contains("直接点本任务"),
                "牵头人无 codegen 权限时，页面上没有补丁包按钮，不许说「直接点本任务」：" + msg);
        assertFalse(msg.contains("②"),
                "无权限时不许出现 ② 这一路（编号出现就等于承诺了第二条路）：" + msg);
        // 甲案要求：说清补丁包要联系有权限的同事导出——不能让人以为这条出路彻底不存在
        assertTrue(msg.contains("联系") && msg.contains("导出补丁包"),
                "必须改成条件句：补丁包需联系有权限的同事导出：" + msg);
        assertFalse(msg.contains("未实现"),
                "形态1 已上线，阻断文案里不许再出现「未实现」：" + msg);

        // 【同源】preview() 回包与 resolve() 抛出的那句必须是同一句话：
        // 原来这句文案是抄在两处的，改一处漏一处是注定的。这里钉住两个入口的一致性。
        GitIdentityResolver.IdentityPreview preview = resolver.preview(repo.getId(), null);
        assertTrue(preview.blocked(), "路径C 在预览里也必须阻断");
        assertFalse(preview.blockReason().contains("直接点本任务"),
                "预览入口同样不许承诺页面上没有的按钮（两处必须同源）：" + preview.blockReason());
        assertTrue(preview.blockReason().contains("联系"),
                "预览入口同样要写清找有权限的同事：" + preview.blockReason());
    }

    /** 给牵头人挂一个角色（真库写 user_role，RbacService 会据此聚合权限点）。 */
    private void grantLeaderRole(Long userId, Long roleId) {
        // 只有一个角色：先清干净，避免共享内存库里演示账号自带的角色把判据污染成「有权限」
        userRoleRepository.deleteByUserId(userId);
        com.bank.aird.entity.UserRole ur = new com.bank.aird.entity.UserRole();
        ur.setId(idGenerator.nextId());
        ur.setUserId(userId);
        ur.setRoleId(roleId);
        userRoleRepository.save(ur);
    }

    @Test
    void pathBWithoutAuthorizationRefBlocks() {
        Repo repo = repo();
        User leader = user("张三", "zhang.san@abc-bank.com", true);
        leader(repo.getId(), leader.getId());
        // 特例开关开启但无授权留痕 → 仍阻断
        codeGenConcurrencyConfig.setAllowServiceAccountImpersonation(true);

        BusinessException e = assertThrows(BusinessException.class,
                () -> resolver.resolve(repo.getId(), null),
                "缺特例授权留痕 → 阻断（fail-closed）");
        assertTrue(e.getMessage().contains("授权留痕"), "给出授权留痕阻断提示");
    }

    @Test
    void pathBWithAuthorizationProducesInjectedIdentity() {
        Repo repo = repo();
        User leader = user("张三", "zhang.san@abc-bank.com", true);
        leader(repo.getId(), leader.getId());
        // 特例开关开启 + 授权留痕 → 路径B 可用（消费账号代提交，committer 由服务账号承担）
        codeGenConcurrencyConfig.setAllowServiceAccountImpersonation(true);
        codeGenConcurrencyConfig.setServiceAccountAuthorizationRef("授权人:安全委员会;授权时间:2026-01-01;范围:repoX");

        ResolvedIdentity identity = resolver.resolve(repo.getId(), null);
        assertEquals(IdentityPath.FORCE_B, identity.path(), "双门禁满足 → 路径B");
        assertEquals("张三", identity.authorName());
        assertTrue(identity.injectedByPlatform(), "路径B = 平台注入身份（injectedByPlatform=true）");
        assertNull(identity.pushCredential(), "路径B 不使用本人凭据（push 用服务账号）");
    }

    @Test
    void validIdentityWithCredentialChoosesPathA() {
        Repo repo = repo();
        User leader = user("张三", "zhang.san@abc-bank.com", true);
        leader(repo.getId(), leader.getId());
        gitCredentialService.bind(leader.getId(), repo.getId(), GitCredentialType.PAT,
                "glpat-abc-123456", null, null);

        ResolvedIdentity identity = resolver.resolve(repo.getId(), null);
        assertEquals(IdentityPath.AUTO_PATH_A, identity.path(), "有本人凭据 → 路径A");
        assertNotNull(identity.pushCredential(), "路径A 携带本人凭据");
        assertTrue(identity.pushCredential().hasSecret());
        assertFalse(identity.injectedByPlatform(), "路径A injectedByPlatform=false（本人 push）");
        identity.clearSecret();
        assertFalse(identity.pushCredential().hasSecret(), "用后即清");
    }

    @Test
    void previewDoesNotThrowAndReportsBlock() {
        Repo repo = repo();
        GitIdentityResolver.IdentityPreview preview = resolver.preview(repo.getId(), null);
        assertTrue(preview.blocked(), "无牵头人 → 预览阻断（不抛异常）");
        assertNotNull(preview.blockReason());
    }
}
