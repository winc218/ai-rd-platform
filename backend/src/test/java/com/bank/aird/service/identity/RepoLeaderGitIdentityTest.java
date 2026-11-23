package com.bank.aird.service.identity;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.GitIdentityConfig;
import com.bank.aird.controller.RepoLeaderController;
import com.bank.aird.dto.identity.RepoLeaderVO;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoLeader;
import com.bank.aird.entity.User;
import com.bank.aird.enums.LeaderGitState;
import com.bank.aird.enums.LeaderSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.repository.RepoLeaderRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.security.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 牵头人 Git 身份状态判定（{@link LeaderGitIdentityResolver}）+ 经控制器的 VO 组装。
 *
 * <p><b>这份用例守的是「结论必须有出处」</b>：{@code RepoDetail} 曾用 {@code ok={true}}
 * 硬编码绿色「Git 身份已维护」，依据只是「这一行有 leaderId」。现在结论来自后端，
 * 这里逐个钉住四个档位、四道闸的判定顺序，以及 <b>VO 层真的把 resolver 的结果送出去</b>。</p>
 *
 * <p><b>两条最容易退化的地方，各有专门用例</b>：</p>
 * <ul>
 *   <li>「verified=true 但域不合法」被误报为 OK —— 只判 verified 不判域就会这样；</li>
 *   <li>「白名单被误配成含个人邮箱域」被误报为 OK —— 只判白名单不判黑名单就会这样
 *       （{@link #whitelistMisconfiguredWithPersonalDomainStillBlocks()}）。</li>
 * </ul>
 */
@SpringBootTest
@Transactional
class RepoLeaderGitIdentityTest {

    @Autowired
    private LeaderGitIdentityResolver resolver;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private IdGenerator idGenerator;
    @Autowired
    private GitIdentityConfig gitIdentityConfig;
    @Autowired
    private RepoLeaderController repoLeaderController;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private RepoLeaderRepository repoLeaderRepository;

    /**
     * 本类守的是<b>「开启域校验」</b>时的判定顺序（四道闸）。
     *
     * <p>v1.3 起该开关默认关闭，所以这里显式打开；关闭时的行为由
     * {@code GitIdentityDomainSwitchOffTest} 专门钉住。还原放 {@code @AfterEach}：
     * 开关是**进程内单例 Bean**，不还原会污染同上下文里的其它用例。</p>
     */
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

    /** 白名单里的域（取自配置，不硬编码，避免配置改了用例假绿）。 */
    private String allowedEmail(String localPart) {
        List<String> allowed = gitIdentityConfig.allowedDomainList();
        assertFalse(allowed.isEmpty(), "测试配置必须至少有一个白名单域，否则本用例无意义");
        return localPart + "@" + allowed.get(0);
    }

    /** 既不在白名单、也不在黑名单的域（走 DOMAIN_NOT_ALLOWED 分支）。 */
    private static final String OUTSIDE_EMAIL = "zhang.san@outside.example";

    private User user(String gitName, String gitEmail, Boolean verified) {
        User u = new User();
        u.setId(idGenerator.nextId());
        u.setUsername("gitstate-" + idGenerator.nextId());
        u.setPasswordHash("x");
        u.setName("牵头人" + idGenerator.nextId());
        u.setRole("DEVELOPER");
        u.setActive(true);
        u.setGitName(gitName);
        u.setGitEmail(gitEmail);
        u.setGitEmailVerified(verified);
        u.setCreatedAt(Instant.now());
        u.setUpdatedAt(Instant.now());
        return userRepository.save(u);
    }

    @Test
    void missingGitFieldsIsNotMaintained() {
        User u = user(null, null, false);
        RepoLeaderVO.LeaderGitIdentity git = resolver.resolve(u);

        assertEquals(LeaderGitState.NOT_MAINTAINED, git.state(), "gitName/gitEmail 都空 → 未维护");
        assertFalse(git.maintained(), "字段没填，maintained 必须是 false");
        assertFalse(git.domainAllowed(), "没有邮箱就谈不上域在白名单");
        assertFalse(git.state().isUsable(), "未维护身份不得参与代码生成");
    }

    @Test
    void gitNamePresentButEmailBlankIsNotMaintained() {
        User u = user("张三", "   ", false);
        RepoLeaderVO.LeaderGitIdentity git = resolver.resolve(u);

        assertEquals(LeaderGitState.NOT_MAINTAINED, git.state(), "gitEmail 只有空白 → 视同未维护");
        assertFalse(git.maintained(), "空白的邮箱不算填了");
    }

    @Test
    void domainNotAllowedIsReportedEvenWhenNotVerified() {
        User u = user("张三", OUTSIDE_EMAIL, false);
        RepoLeaderVO.LeaderGitIdentity git = resolver.resolve(u);

        assertEquals(LeaderGitState.DOMAIN_NOT_ALLOWED, git.state(), "域不在白名单先于 verified 判定");
        assertTrue(git.maintained(), "字段都填了 → maintained=true（与 state 不是一回事）");
        assertFalse(git.domainAllowed());
        assertFalse(git.emailVerified());
        assertFalse(git.state().isUsable());
    }

    /**
     * 关键回归：只需要一次「只判 verified 不判域」的实现退化，这条就会红。
     */
    @Test
    void verifiedButDomainNotAllowedIsStillDomainNotAllowed() {
        User u = user("张三", OUTSIDE_EMAIL, true);
        RepoLeaderVO.LeaderGitIdentity git = resolver.resolve(u);

        assertEquals(LeaderGitState.DOMAIN_NOT_ALLOWED, git.state(),
                "gitEmailVerified=true 但域不在白名单 → 仍必须是 DOMAIN_NOT_ALLOWED（不许报 OK）");
        assertTrue(git.emailVerified(), "事实层面 verified 确实是 true");
        assertFalse(git.domainAllowed(), "事实层面域确实不合法");
        assertFalse(git.state().isUsable(), "域不合法 → 代码生成会被阻断，界面不能说能用");
    }

    @Test
    void allowedDomainButNotVerifiedIsEmailUnverified() {
        User u = user("张三", allowedEmail("zhang.san"), false);
        RepoLeaderVO.LeaderGitIdentity git = resolver.resolve(u);

        assertEquals(LeaderGitState.EMAIL_UNVERIFIED, git.state(), "域合法但 verified=false → 邮箱未验证");
        assertTrue(git.maintained());
        assertTrue(git.domainAllowed());
        assertFalse(git.state().isUsable());
    }

    @Test
    void fullyConfiguredIsOk() {
        User u = user("张三", allowedEmail("zhang.san"), true);
        RepoLeaderVO.LeaderGitIdentity git = resolver.resolve(u);

        assertEquals(LeaderGitState.OK, git.state(), "域合法 + verified → 可用于代码生成");
        assertTrue(git.maintained());
        assertTrue(git.domainAllowed());
        assertTrue(git.emailVerified());
        assertTrue(git.state().isUsable());
        assertEquals("张三", git.gitName(), "事实字段原样返回");
        assertEquals(allowedEmail("zhang.san"), git.gitEmail());
    }

    @Test
    void emailDomainComparisonIgnoresCase() {
        // 与 GitIdentityValidator 同一条口径：小写归一后比对，大小写不同不改变结论
        User u = user("张三", "Zhang.San@" + gitIdentityConfig.allowedDomainList().get(0).toUpperCase(), true);
        assertEquals(LeaderGitState.OK, resolver.resolve(u).state(),
                "域比对应小写归一（与 GitIdentityValidator 同一份实现）");
    }

    @Test
    void stateLabelAndHintAreAlwaysPresent() {
        List<RepoLeaderVO.LeaderGitIdentity> all = List.of(
                resolver.resolve(user(null, null, false)),
                resolver.resolve(user("张三", OUTSIDE_EMAIL, true)),
                resolver.resolve(user("李四", allowedEmail("li.si"), false)),
                resolver.resolve(user("王五", allowedEmail("wang.wu"), true)));

        assertEquals(4, LeaderGitState.values().length, "档位数量变了就要同步本用例与前端映射");
        for (RepoLeaderVO.LeaderGitIdentity git : all) {
            assertNotNull(git.state(), "state 不许为 null（前端靠它配色）");
            assertFalse(git.stateLabel() == null || git.stateLabel().isBlank(),
                    "stateLabel 不许为空：" + git.state());
            assertFalse(git.hint() == null || git.hint().isBlank(), "hint 不许为空：" + git.state());
        }
    }

    /**
     * OK 档的 hint 必须留那句「不验证提交人身份」——否则「已配置」会被读成「身份已验证」。
     */
    @Test
    void okHintDeniesIdentityVerification() {
        RepoLeaderVO.LeaderGitIdentity ok = resolver.resolve(user("王五", allowedEmail("wang.wu"), true));
        assertEquals(LeaderGitState.OK, ok.state());
        assertTrue(ok.hint().contains("不验证提交人身份"),
                "OK 的 hint 必须写明「平台只校验配置，不验证提交人身份」，实际：" + ok.hint());
        assertTrue(ok.stateLabel().contains("配置"), "OK 的文案说的是「配置」，不是「已验证身份」：" + ok.stateLabel());
    }

    @Test
    void domainNotAllowedHintTellsTheWhitelist() {
        RepoLeaderVO.LeaderGitIdentity bad = resolver.resolve(user("张三", OUTSIDE_EMAIL, true));
        assertEquals(LeaderGitState.DOMAIN_NOT_ALLOWED, bad.state());
        for (String domain : gitIdentityConfig.allowedDomainList()) {
            assertTrue(bad.hint().contains(domain),
                    "hint 要写出当前白名单（可操作），缺 " + domain + "：" + bad.hint());
        }
    }

    @Test
    void nullUserIsNotMaintainedAndDoesNotPretendToKnow() {
        RepoLeaderVO.LeaderGitIdentity git = resolver.resolve(null);

        assertEquals(LeaderGitState.NOT_MAINTAINED, git.state(), "用户不存在 → 保守判为未维护（不得默认 OK）");
        assertFalse(git.maintained());
        assertFalse(git.stateLabel().isBlank());
        assertFalse(git.hint().isBlank());
        assertTrue(git.hint().contains("不存在"), "用户不存在时的 hint 不该教人去补 Git 身份：" + git.hint());
    }

    // ---------- 黑名单闸（第三道闸） ----------

    private String blockedEmail() {
        List<String> blocked = gitIdentityConfig.blockedDomainList();
        assertFalse(blocked.isEmpty(), "测试配置必须至少有一个黑名单域，否则本用例无意义");
        return "zhang.san@" + blocked.get(0);
    }

    /**
     * 个人邮箱域 → 域不合法（不是 OK）。删掉 resolver 里的 {@code isBlockedDomain} 闸，
     * 这条会红：域恰好被加进白名单时，它就会变成 OK。
     */
    @Test
    void blockedPersonalEmailDomainIsDomainNotAllowed() {
        RepoLeaderVO.LeaderGitIdentity git = resolver.resolve(user("张三", blockedEmail(), true));

        assertEquals(LeaderGitState.DOMAIN_NOT_ALLOWED, git.state(), "个人邮箱域必须判为域不合法（不许报 OK）");
        assertFalse(git.domainAllowed(), "被明确禁止的域不能算「在白名单内」");
        assertFalse(git.state().isUsable());
        assertTrue(git.hint().contains("禁止") || git.hint().contains("个人邮箱"),
                "黑名单命中的 hint 必须点明「禁止 / 个人邮箱」，不能和「没在白名单里」共用一套话：" + git.hint());
    }

    /**
     * <b>复现 QA 探针</b>：把白名单误配成含 {@code gmail.com} 时，界面曾给出 {@code OK}
     * 而 {@code validateOrThrow} 仍因黑名单阻断——「界面说能用、系统实际不用」。
     * 这条把那次探针固化成永久回归：黑名单优先于白名单。
     *
     * <p><b>validator 必须一起换掉</b>：域判定发生在 {@link GitIdentityValidator} 内部，
     * 用的是它自己注入的配置。只把误配的 config 交给 resolver，白名单实际上没被改，
     * 这条用例会「看起来在测误配，其实测的是正常配置」——第一次变异自证就是这么发现它的。</p>
     */
    @Test
    void whitelistMisconfiguredWithPersonalDomainStillBlocks() {
        List<String> blocked = gitIdentityConfig.blockedDomainList();
        assertFalse(blocked.isEmpty(), "测试配置必须至少有一个黑名单域");
        String personal = blocked.get(0);

        GitIdentityConfig misconfigured = new GitIdentityConfig();
        // 这个用例验的是「开启域校验时」黑名单优先于白名单，必须显式打开开关：
        // 默认关闭后域闸整段跳过，不打开这条会变成「测误配、其实压根没判域」。
        misconfigured.setEnforceDomain(true);
        misconfigured.setAllowedDomains(String.join(",", gitIdentityConfig.allowedDomainList()) + "," + personal);
        misconfigured.setBlockedDomains(personal);
        // 误配的配置要同时进入 validator（域判定在这里）与 resolver（hint 文案在这里）
        LeaderGitIdentityResolver probe = new LeaderGitIdentityResolver(
                new GitIdentityValidator(misconfigured, userRepository, mock(GitLabSyncService.class)),
                misconfigured);
        // 前提自检：这确实是一个「白名单含个人邮箱域」的配置，否则下面的断言没意义
        assertTrue(probe.allowedDomainsText().contains(personal),
                "前提没成立：误配后的白名单不含 " + personal + "，本用例测不到目标场景");

        RepoLeaderVO.LeaderGitIdentity git = probe.resolve(user("张三", "zhang.san@" + personal, true));

        assertEquals(LeaderGitState.DOMAIN_NOT_ALLOWED, git.state(),
                "白名单被误配成含个人邮箱域时，黑名单仍优先——否则界面说 OK、生成时被阻断");
        assertFalse(git.state().isUsable());
        assertTrue(git.hint().contains("禁止") || git.hint().contains("个人邮箱"),
                "hint 要指向「白名单被误配」这个排查方向：" + git.hint());
    }

    /** 黑名单与「不在白名单」共用同一个 state（用户下一步相同），但 hint 必须不同（排查方向不同）。 */
    @Test
    void blockedDomainHintDiffersFromNotWhitelistedHint() {
        RepoLeaderVO.LeaderGitIdentity blocked = resolver.resolve(user("张三", blockedEmail(), true));
        RepoLeaderVO.LeaderGitIdentity outside = resolver.resolve(user("李四", OUTSIDE_EMAIL, true));

        assertEquals(blocked.state(), outside.state(), "两者共用 DOMAIN_NOT_ALLOWED（对用户的可操作下一步相同）");
        assertNotEquals(blocked.hint(), outside.hint(), "但排查方向不同，hint 不许一字不差");
        assertTrue(outside.hint().contains("不在行内白名单"), "「不在白名单」的 hint 说的是白名单：" + outside.hint());
        assertTrue(blocked.hint().contains("黑名单") || blocked.hint().contains("禁止"),
                "黑名单命中的 hint 说的是被禁止：" + blocked.hint());
    }

    // ---------- 经 controller 的 VO 层（防止 toVO 把 resolve 结果丢掉） ----------

    /**
     * <b>为什么必须有这条</b>：上面所有用例都直接断言 {@code resolver.resolve(u)}，
     * 一条都没经过 {@code RepoLeaderController}。若 {@code toVO} 里把 {@code resolve(user)}
     * 写成了 {@code null}，{@code RepoLeaderVO.of} 的兜底会给一个 NOT_MAINTAINED，
     * 上面照样全绿——界面却对所有牵头人一律显示「未维护」。
     */
    @Test
    void controllerListFlowsResolverOutputIntoVO() {
        User okUser = user("张三", allowedEmail("zhao.liu"), true);
        User badUser = user("李四", OUTSIDE_EMAIL, true);
        Repo repo = repo();
        leader(repo.getId(), okUser.getId());
        leader(repo.getId(), badUser.getId());

        List<RepoLeaderVO> vos = withRepoManage(() -> repoLeaderController.list(repo.getId()).data());
        assertEquals(2, vos.size(), "两条牵头人记录都应返回");

        for (RepoLeaderVO vo : vos) {
            assertNotNull(vo.git(), "VO.git 不许为 null（前端靠它配色）");
            assertNotNull(vo.git().state(), "state 不许为 null");
            assertFalse(vo.git().stateLabel() == null || vo.git().stateLabel().isBlank(), "stateLabel 不许为空");
            assertFalse(vo.git().hint() == null || vo.git().hint().isBlank(), "hint 不许为空");
        }

        // 逐字比对 resolver 的输出：证明三项真的从 resolver 流出来，而不是 of() 的兜底文案
        RepoLeaderVO okVo = byLeaderId(vos, okUser.getId());
        RepoLeaderVO.LeaderGitIdentity expectedOk = resolver.resolve(okUser);
        assertEquals(expectedOk.state(), okVo.git().state(), "controller 没把 resolver 的 state 带出来");
        assertEquals(expectedOk.stateLabel(), okVo.git().stateLabel(), "controller 没把 stateLabel 带出来");
        assertEquals(expectedOk.hint(), okVo.git().hint(), "controller 没把 hint 带出来（可能走了 of() 兜底）");
        assertEquals(LeaderGitState.OK, okVo.git().state(), "OK 场景在 VO 层也要是 OK");
        assertTrue(okVo.git().hint().contains("不验证提交人身份"), "VO 层的 OK hint 也要带那句限定：" + okVo.git().hint());
        assertEquals(okUser.getName(), okVo.leaderName(), "leaderName 一并带出");

        // 第二个 state：防止「只接了 OK 一种」
        RepoLeaderVO badVo = byLeaderId(vos, badUser.getId());
        RepoLeaderVO.LeaderGitIdentity expectedBad = resolver.resolve(badUser);
        assertEquals(LeaderGitState.DOMAIN_NOT_ALLOWED, badVo.git().state(), "非 OK 场景在 VO 层也要如实透出");
        assertEquals(expectedBad.hint(), badVo.git().hint(), "非 OK 场景的 hint 也要来自 resolver");
        assertNotEquals(okVo.git().hint(), badVo.git().hint(), "两种 state 的 hint 不该一样（否则等于没接状态）");
    }

    private RepoLeaderVO byLeaderId(List<RepoLeaderVO> vos, Long leaderId) {
        return vos.stream()
                .filter(vo -> leaderId.equals(vo.leaderId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("列表里没有 leaderId=" + leaderId + " 的记录"));
    }

    /** 以 {@code repo:manage} 权限执行（list 上有 {@code @PreAuthorize}）。 */
    private <T> T withRepoManage(Supplier<T> action) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new UserPrincipal(1L, "gitstate-tester", "ADMIN"), null,
                List.of(new SimpleGrantedAuthority("repo:manage"))));
        try {
            return action.get();
        } finally {
            SecurityContextHolder.clearContext();
        }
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

    private RepoLeader leader(Long repoId, Long leaderId) {
        RepoLeader l = new RepoLeader();
        l.setId(idGenerator.nextId());
        l.setRepoId(repoId);
        l.setLeaderId(leaderId);
        l.setSource(LeaderSource.REPO);
        l.setManualOverride(false);
        l.setCreatedAt(Instant.now());
        l.setUpdatedAt(Instant.now());
        return repoLeaderRepository.save(l);
    }
}
