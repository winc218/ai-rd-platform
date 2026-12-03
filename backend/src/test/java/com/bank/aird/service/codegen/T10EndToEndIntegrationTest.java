package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.CodeGenConcurrencyConfig;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.dto.claim.ClaimDetailVO;
import com.bank.aird.dto.claim.RequirementClaimsVO;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CommitIdentitySnapshot;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.enums.IdentityPath;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.CommitPublisher;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CommitIdentitySnapshotRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.StateMachineService;
import com.bank.aird.service.claim.ClaimBlockedException;
import com.bank.aird.service.claim.ClaimConsistencyInspector;
import com.bank.aird.service.claim.ClaimGate;
import com.bank.aird.service.claim.ClaimReminderService;
import com.bank.aird.service.claim.CodeGenClaimService;
import com.bank.aird.service.identity.CommitIdentity;
import com.bank.aird.service.identity.GitCredentialService;
import com.bank.aird.service.identity.IdentityUnresolvedException;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.bank.aird.support.PlatformPush;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T10 集成联调（Mock GitLab，收口）：模式A 路径A 全链路（提交身份注入 + 快照 + 认领门禁 + 放行）
 * / 路径B 阻断 / 多仓库门槛（#59=A）/ 模式B author 一致性 / 催办幂等 / 一致性巡检 / AI 解析链。
 */
// 路径A 声明：本类断言的是「平台建分支/提交/建 MR」，能力保留、默认已关（见 PlatformPush）。
@TestPropertySource(properties = PlatformPush.ENABLED)
@SpringBootTest
@Transactional
class T10EndToEndIntegrationTest {

    @Autowired
    private PlatformGenCoordinator platformGenCoordinator;
    @Autowired
    private LocalAgentGenCoordinator localAgentGenCoordinator;
    @Autowired
    private CodeGenClaimService codeGenClaimService;
    @Autowired
    private ClaimGate claimGate;
    @Autowired
    private StateMachineService stateMachineService;
    @Autowired
    private GitLabSyncService gitLabSyncService;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private GitCredentialService gitCredentialService;
    @Autowired
    private ClaimConsistencyInspector claimConsistencyInspector;
    @Autowired
    private ClaimReminderService claimReminderService;
    @Autowired
    private CodeGenConcurrencyConfig codeGenConcurrencyConfig;
    @Autowired
    private GitLabConfig gitLabConfig;
    @Autowired
    private CommitIdentitySnapshotRepository commitIdentitySnapshotRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private IdGenerator idGenerator;

    private IdentityPath originalPath;
    private boolean originalAllowSa;
    private boolean originalRequireAll;
    private String originalAuthRef;
    private String originalToken;

    @BeforeEach
    void setUp() {
        gitLabApiClient.resetMock();
        originalPath = codeGenConcurrencyConfig.getIdentityPath();
        originalAllowSa = codeGenConcurrencyConfig.isAllowServiceAccountImpersonation();
        originalRequireAll = codeGenConcurrencyConfig.isClaimRequireAllRepos();
        originalAuthRef = codeGenConcurrencyConfig.getServiceAccountAuthorizationRef();
        originalToken = gitLabConfig.getToken();
        codeGenConcurrencyConfig.setIdentityPath(IdentityPath.AUTO_PATH_A);
        codeGenConcurrencyConfig.setAllowServiceAccountImpersonation(false);
        codeGenConcurrencyConfig.setServiceAccountAuthorizationRef("");
        codeGenConcurrencyConfig.setClaimRequireAllRepos(true);
    }

    @AfterEach
    void tearDown() {
        codeGenConcurrencyConfig.setIdentityPath(originalPath);
        codeGenConcurrencyConfig.setAllowServiceAccountImpersonation(originalAllowSa);
        codeGenConcurrencyConfig.setServiceAccountAuthorizationRef(originalAuthRef);
        codeGenConcurrencyConfig.setClaimRequireAllRepos(originalRequireAll);
        gitLabConfig.setToken(originalToken);
    }

    // ---------- 夹具 ----------

    private User leader(String email, String gitAccount) {
        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail(email);
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef(gitAccount);
        return userRepository.save(dev);
    }

    private Repo repo(String key, User owner) {
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, owner == null ? null : owner.getId()));
    }

    private Requirement requirement(String prefix) {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-" + prefix + "-" + r.getId());
        r.setTitle("端到端联调需求");
        r.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        Requirement saved = requirementRepository.save(r);
        story(saved);
        return saved;
    }

    /**
     * 播种特性故事。
     *
     * <p>⑤ 改造后 {@code PlatformGenCoordinator} 按故事逐个调模型；本需求没有故事就 fail-closed
     * （{@code BusinessException.conflict("本需求还没有确认的特性故事…")}）。这些用例测的是提交与认领，
     * 与故事内容无关，但仍必须先有故事——否则测到的就不是它想测的那条路径了。</p>
     */
    private UserStory story(Requirement r) {
        UserStory s = new UserStory();
        s.setId(idGenerator.nextId());
        s.setCode("US-TEST-" + s.getId());
        s.setRequirementId(r.getId());
        s.setTitle(r.getTitle() + " 特性故事");
        s.setCreatedAt(Instant.now());
        s.setUpdatedAt(Instant.now());
        return userStoryRepository.save(s);
    }

    private void link(Long requirementId, Long repoId) {
        ReqRepoLink link = new ReqRepoLink();
        link.setId(idGenerator.nextId());
        link.setRequirementId(requirementId);
        link.setRepoId(repoId);
        link.setSource(LinkSource.MANUAL);
        link.setCreatedAt(Instant.now());
        link.setUpdatedAt(Instant.now());
        reqRepoLinkRepository.save(link);
    }

    private String projectRef(Repo repo) {
        return repo.getProjectId() != null && !repo.getProjectId().isBlank()
                ? repo.getProjectId() : repo.getRepoKey();
    }

    // ---------- ① 模式A · 路径A 全链路 ----------

    @Test
    void modeAPathAFullChainInjectsLeaderIdentityAndReleasesStage6() {
        User leader = leader("patha-leader@abc-bank.com", "patha-leader-git");
        Repo repo = repo("t10-patha", leader);
        Requirement req = requirement("T10PA");
        link(req.getId(), repo.getId());
        // 路径A：牵头人绑定个人凭据（PAT，scope 含 write_repository）
        gitCredentialService.bind(leader.getId(), repo.getId(), GitCredentialType.PAT, "glpat-leader-abc123", null, null);

        List<CodeGenTask> tasks = platformGenCoordinator.run(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName());
        assertEquals(1, tasks.size());
        CodeGenTask task = codeGenTaskRepository.findById(tasks.get(0).getId()).orElseThrow();

        // 提交身份快照：author=committer=牵头人；路径A injectedByPlatform=false
        assertNotNull(task.getIdentitySnapshotId(), "应写 CommitIdentitySnapshot");
        CommitIdentitySnapshot snap = commitIdentitySnapshotRepository
                .findFirstByCodeGenTaskIdOrderByIdDesc(task.getId()).orElseThrow();
        assertEquals("张开发", snap.getAuthorName());
        assertEquals("patha-leader@abc-bank.com", snap.getAuthorEmail());
        assertEquals(snap.getAuthorName(), snap.getCommitterName(), "author=committer（R2）");
        assertEquals(snap.getAuthorEmail(), snap.getCommitterEmail());
        assertEquals("abc-bank.com", snap.getEmailDomain());
        assertFalse(snap.getInjectedByPlatform(), "路径A injectedByPlatform=false（本人凭据 push）");
        assertEquals(leader.getId(), snap.getResolvedLeaderId());
        assertEquals(task.getCommitSha(), snap.getCommitSha());

        // 提交对象回查：author/committer 均为牵头人（与客户 GitLab 能力基线 A6 一致）
        GitLabSyncService.CommitAuthorInfo author = gitLabSyncService.getCommitAuthor(repo.getId(), task.getCommitSha());
        assertTrue(author.exists());
        assertEquals("patha-leader@abc-bank.com", author.authorEmail());
        assertEquals("patha-leader@abc-bank.com", author.committerEmail());

        // 进入认领卡点（卡点⑥，阶段⑤尾段）
        assertEquals(ClaimStatus.WAIT_APPROVE, task.getClaimStatus());
        assertEquals(RequirementStatus.CODE_GEN_REVIEWING,
                requirementRepository.findById(req.getId()).orElseThrow().getStatus());

        // 未 approve → ClaimGate 阻断进入阶段⑥
        Requirement reloaded = requirementRepository.findById(req.getId()).orElseThrow();
        ClaimBlockedException blocked = assertThrows(ClaimBlockedException.class,
                () -> stateMachineService.transition(reloaded, RequirementStatus.UNIT_TEST_VERIFYING,
                        null, "AI", "TEST", null));
        assertFalse(blocked.getUnclaimed().isEmpty(), "未认领清单非空");

        // 牵头人在 GitLab approve（approve 人 = 牵头人）→ 回查感知 → CLAIMED → 放行阶段⑥
        gitLabApiClient.simulateMockMrApprove(projectRef(repo), task.getMrIid(), List.of("patha-leader-git"));
        ClaimDetailVO claimed = codeGenClaimService.refreshClaim(task.getId(), CodeGenClaimService.SRC_MANUAL);
        assertEquals(ClaimStatus.CLAIMED.name(), claimed.claimStatus());
        assertTrue(claimed.claimed());
        assertEquals(leader.getId(), claimed.claimedBy());
        assertTrue(claimGate.isSatisfied(req.getId()));
        assertEquals(RequirementStatus.UNIT_TEST_VERIFYING,
                requirementRepository.findById(req.getId()).orElseThrow().getStatus());
    }

    // ---------- ② 多仓库门槛（#59=A：全仓库认领后放行） ----------

    @Test
    void multiRepoStrictGateBlocksPartialThenReleasesAllClaimed() {
        User leader = leader("multi-leader@abc-bank.com", "multi-leader-git");
        Repo repoA = repo("t10-multi-a", leader);
        Repo repoB = repo("t10-multi-b", leader);
        Repo repoC = repo("t10-multi-c", leader);
        Requirement req = requirement("T10MULTI");
        link(req.getId(), repoA.getId());
        link(req.getId(), repoB.getId());
        link(req.getId(), repoC.getId());
        // P0 修复：默认路径A 须绑定个人凭据（默认凭据覆盖全部仓库），否则 fail-closed 阻断
        gitCredentialService.bind(leader.getId(), null, GitCredentialType.PAT, "glpat-multi-abc123", null, null);

        List<CodeGenTask> tasks = platformGenCoordinator.run(req.getId(),
                List.of(repoA.getId(), repoB.getId(), repoC.getId()), leader.getId(), leader.getName());
        assertEquals(3, tasks.size());

        // 认领 A、B（部分认领）→ 不放行
        for (CodeGenTask t : tasks) {
            if (t.getRepoId().equals(repoA.getId()) || t.getRepoId().equals(repoB.getId())) {
                Repo r = t.getRepoId().equals(repoA.getId()) ? repoA : repoB;
                gitLabApiClient.simulateMockMrApprove(projectRef(r), t.getMrIid(), List.of("multi-leader-git"));
                codeGenClaimService.refreshClaim(t.getId(), CodeGenClaimService.SRC_MANUAL);
            }
        }
        RequirementClaimsVO partial = codeGenClaimService.claimsOfRequirement(req.getId());
        assertEquals(3, partial.totalCount());
        assertEquals(2, partial.claimedCount());
        assertFalse(partial.gateSatisfied(), "部分认领 → 严格门槛不放行（#59=A）");
        assertEquals(RequirementStatus.CODE_GEN_REVIEWING,
                requirementRepository.findById(req.getId()).orElseThrow().getStatus());

        // 认领 C（全部认领）→ 放行
        CodeGenTask taskC = tasks.stream().filter(t -> t.getRepoId().equals(repoC.getId())).findFirst().orElseThrow();
        gitLabApiClient.simulateMockMrApprove(projectRef(repoC), taskC.getMrIid(), List.of("multi-leader-git"));
        codeGenClaimService.refreshClaim(taskC.getId(), CodeGenClaimService.SRC_MANUAL);
        assertTrue(claimGate.isSatisfied(req.getId()));
        assertEquals(RequirementStatus.UNIT_TEST_VERIFYING,
                requirementRepository.findById(req.getId()).orElseThrow().getStatus());
    }

    // ---------- ③ 模式B · author 一致性校验 ----------

    @Test
    void modeBAuthorMismatchBlocksVerifyFailed() {
        User leader = leader("modeb-leader@abc-bank.com", "modeb-leader-git");
        Repo repo = repo("t10-modeb", leader);
        Requirement req = requirement("T10MB");
        link(req.getId(), repo.getId());

        CodeGenTask task = localAgentGenCoordinator.start(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName()).get(0);
        String branch = "feature/" + req.getCode();
        localAgentGenCoordinator.registerBranch(task.getId(), branch, leader.getId(), leader.getName());

        // 冒名作者（author != 登记牵头人）
        gitLabApiClient.simulateMockCommit(projectRef(repo), "sha-t10-modeb", branch,
                "李冒名", "hacker@evil.com", "李冒名", "hacker@evil.com", "feat: fake", List.of("a/A.java"));
        gitLabApiClient.simulateMockBranch(projectRef(repo), branch, "sha-t10-modeb");

        CodeGenTask failed = localAgentGenCoordinator.confirmLocal(task.getId(), branch, leader.getId(), leader.getName());
        assertEquals(CodeGenStatus.BLOCKED_VERIFY_FAILED, failed.getStatus(), "author 不一致 → 回查失败，不放行");
        assertFalse(failed.getGitlabVerified());
    }

    // ---------- ④ 路径B 双门禁（开关 + 授权留痕） ----------

    @Test
    void pathBBlocksWhenSwitchOffNoSilentDowngrade() {
        User leader = leader("pathb-leader@abc-bank.com", "pathb-leader-git");
        Repo repo = repo("t10-pathb", leader);
        Requirement req = requirement("T10PB");
        link(req.getId(), repo.getId());

        codeGenConcurrencyConfig.setIdentityPath(IdentityPath.FORCE_B);
        codeGenConcurrencyConfig.setAllowServiceAccountImpersonation(false);
        BusinessException e = assertThrows(BusinessException.class,
                () -> platformGenCoordinator.run(req.getId(), List.of(repo.getId()),
                        leader.getId(), leader.getName()),
                "路径B 特例开关未开启 → 明确阻断（不静默降级为 A/C）");
        assertTrue(e.getMessage().contains("特例授权"), "给出明确阻断提示");
    }

    @Test
    void pathBBlocksWhenSwitchOnButNoAuthorizationRef() {
        User leader = leader("pathb-ref-leader@abc-bank.com", "pathb-ref-leader-git");
        Repo repo = repo("t10-pathb-ref", leader);
        Requirement req = requirement("T10PBR");
        link(req.getId(), repo.getId());

        // 特例开关开启，但无特例授权留痕 → 仍阻断（60-3）
        codeGenConcurrencyConfig.setIdentityPath(IdentityPath.FORCE_B);
        codeGenConcurrencyConfig.setAllowServiceAccountImpersonation(true);
        codeGenConcurrencyConfig.setServiceAccountAuthorizationRef("");
        BusinessException e = assertThrows(BusinessException.class,
                () -> platformGenCoordinator.run(req.getId(), List.of(repo.getId()),
                        leader.getId(), leader.getName()),
                "缺特例授权留痕 → 阻断");
        assertTrue(e.getMessage().contains("授权留痕"), "给出授权留痕阻断提示");
    }

    @Test
    void pathBWithAuthorizationAllowsAndSnapshotInjectedTrue() {
        User leader = leader("pathb-ok-leader@abc-bank.com", "pathb-ok-leader-git");
        Repo repo = repo("t10-pathb-ok", leader);
        Requirement req = requirement("T10PBO");
        link(req.getId(), repo.getId());

        // 服务账号 Token（Mock 将据此把 committer 置为服务账号）
        gitLabConfig.setToken("glpat-service-account-xyz");
        codeGenConcurrencyConfig.setIdentityPath(IdentityPath.FORCE_B);
        codeGenConcurrencyConfig.setAllowServiceAccountImpersonation(true);
        codeGenConcurrencyConfig.setServiceAccountAuthorizationRef(
                "授权人:安全委员会;授权时间:2026-01-01;范围:repoX");

        List<CodeGenTask> tasks = platformGenCoordinator.run(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName());
        CodeGenTask task = codeGenTaskRepository.findById(tasks.get(0).getId()).orElseThrow();
        assertEquals(CodeGenStatus.REVIEWING, task.getStatus(), "路径B 双门禁满足 → 正常收尾");

        CommitIdentitySnapshot snap = commitIdentitySnapshotRepository
                .findFirstByCodeGenTaskIdOrderByIdDesc(task.getId()).orElseThrow();
        assertEquals("张开发", snap.getAuthorName(), "author 注入为牵头人");
        assertTrue(snap.getInjectedByPlatform(), "路径B = 平台注入身份（injectedByPlatform=true）");
        assertEquals(gitLabConfig.getServiceAccountEmail(), snap.getCommitterEmail(),
                "快照如实记录 committer=服务账号（P1-2）");
        assertNotEquals("pathb-ok-leader@abc-bank.com", snap.getCommitterEmail(),
                "committer 不得伪记为牵头人");
    }

    // ---------- ④b Mock 如实语义：服务账号回退 push 不得假绿 committer=牵头人 ----------

    @Test
    void serviceAccountFallbackNeverMarksCommitterAsLeader() {
        User leader = leader("honest-leader@abc-bank.com", "honest-leader-git");
        Repo repo = repo("t10-honest", leader);
        String branch = "feature/REQ-HONEST";
        gitLabConfig.setToken("glpat-service-account-xyz");

        gitLabSyncService.createBranch(repo.getId(), branch, null);
        // pushCredential=null → 回退服务账号 Token 鉴权
        CommitPublisher.CommitResult commit = gitLabSyncService.commitFiles(repo.getId(), branch,
                List.of(new CommitPublisher.FileBlob("create", "a/A.java", "class A {}")),
                "feat: 服务账号代 push", new CommitIdentity("张开发", "honest-leader@abc-bank.com"), null);

        GitLabSyncService.CommitAuthorInfo info = gitLabSyncService.getCommitAuthor(repo.getId(), commit.sha());
        assertTrue(info.exists());
        assertEquals("honest-leader@abc-bank.com", info.authorEmail(), "author = 牵头人（注入）");
        assertEquals(gitLabConfig.getServiceAccountEmail(), info.committerEmail(),
                "committer = 服务账号（如实反映真实鉴权账号，不假绿为牵头人）");
        assertNotEquals("honest-leader@abc-bank.com", info.committerEmail(),
                "pushCredential==null 时 committer 不得等于牵头人");
    }

    // ---------- ④c 未绑定凭据（默认配置）→ 阻断，不产生提交/MR ----------

    @Test
    void unboundCredentialBlocksNoCommitOrMr() {
        User leader = leader("block-leader@abc-bank.com", "block-leader-git");
        Repo repo = repo("t10-block", leader);
        Requirement req = requirement("T10BLK");
        link(req.getId(), repo.getId());
        // 默认路径A + 无个人凭据 + 未获特例 → fail-closed 阻断（不得回退服务账号代 push，60-3）
        assertThrows(IdentityUnresolvedException.class,
                () -> platformGenCoordinator.run(req.getId(), List.of(repo.getId()),
                        leader.getId(), leader.getName()),
                "未绑定凭据 → 阻断");
        assertTrue(codeGenTaskRepository.findByRequirementId(req.getId()).stream()
                        .allMatch(t -> t.getCommitSha() == null && t.getMrIid() == null),
                "阻断时不产生提交 / MR（任务即便存在也无 commitSha / mrIid）");
        assertEquals(0, gitLabApiClient.callLog().stream()
                        .filter(c -> c.startsWith("commitFiles")).count(),
                "阻断时不得调用 Commits API 提交");
        assertEquals(0, gitLabApiClient.callLog().stream()
                        .filter(c -> c.startsWith("createMergeRequest")).count(),
                "阻断时不得建 MR");
    }

    // ---------- ⑤ 催办：超阈值触发一次 + 幂等 ----------

    @Test
    void reminderTriggersOnceAndIsIdempotent() {
        User leader = leader("remind-leader@abc-bank.com", "remind-leader-git");
        Repo repo = repo("t10-remind", leader);
        Requirement req = requirement("T10REM");
        link(req.getId(), repo.getId());
        gitCredentialService.bind(leader.getId(), null, GitCredentialType.PAT, "glpat-remind-abc", null, null);

        List<CodeGenTask> tasks = platformGenCoordinator.run(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName());
        CodeGenTask task = codeGenTaskRepository.findById(tasks.get(0).getId()).orElseThrow();
        task.setApproveWaitingSince(Instant.now().minus(3, ChronoUnit.DAYS));
        codeGenTaskRepository.save(task);

        assertTrue(claimReminderService.dueTasks().stream().anyMatch(t -> t.getId().equals(task.getId())),
                "超过阈值（默认 2 天）应命中催办");
        claimReminderService.remindAuto(task.getId());
        int first = claimReminderService.records(task.getId()).size();
        assertTrue(first > 0, "应发催办");
        // 同一时间窗口重复调度 → 幂等，不重复发送
        claimReminderService.remindAuto(task.getId());
        assertEquals(first, claimReminderService.records(task.getId()).size(), "重复调度不得重复发送（幂等）");
    }

    // ---------- ⑥ 一致性巡检：未认领却已合并 → 检出 ----------

    @Test
    void consistencyInspectorDetectsUnclaimedButMerged() {
        User leader = leader("inspect-leader@abc-bank.com", "inspect-leader-git");
        Repo repo = repo("t10-inspect", leader);
        Requirement req = requirement("T10INSP");
        link(req.getId(), repo.getId());
        gitCredentialService.bind(leader.getId(), null, GitCredentialType.PAT, "glpat-inspect-abc", null, null);

        List<CodeGenTask> tasks = platformGenCoordinator.run(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName());
        CodeGenTask task = tasks.get(0);
        // 绕过平台直接在 GitLab 合并
        gitLabApiClient.simulateMockMrMerged(projectRef(repo), task.getMrIid());

        var result = claimConsistencyInspector.run(req.getId(), null);
        assertTrue(result.bypassDetected(), "应检出「未认领却已合并」绕过");
        assertTrue(result.findings().stream().anyMatch(f -> f.bypass()));
        assertFalse(codeGenTaskRepository.findById(task.getId()).orElseThrow().getClaimed());
    }

    // ---------- ⑦ 与客户 GitLab 能力基线核对（Mock 调用路径） ----------

    @Test
    void gitLabCapabilityBaselinePathsInvoked() {
        User leader = leader("baseline-leader@abc-bank.com", "baseline-leader-git");
        Repo repo = repo("t10-baseline", leader);
        Requirement req = requirement("T10BL");
        link(req.getId(), repo.getId());
        var cred = gitCredentialService.bind(leader.getId(), repo.getId(), GitCredentialType.PAT,
                "glpat-baseline-xyz", null, null);
        // 凭据校验（GET /user）
        gitCredentialService.verify(leader.getId(), cred.getId());

        List<CodeGenTask> tasks = platformGenCoordinator.run(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName());
        CodeGenTask task = tasks.get(0);
        // 邮箱映射校验（GET /users?search=）
        gitLabSyncService.getCommitAuthor(repo.getId(), task.getCommitSha());
        // approve 回查（GET .../approvals）
        gitLabSyncService.verifyMrApproval(repo.getId(), task.getMrIid());

        List<String> calls = gitLabApiClient.callLog();
        assertTrue(calls.stream().anyMatch(c -> c.startsWith("whoAmI")), "凭据校验调用 GET /user");
        assertTrue(calls.stream().anyMatch(c -> c.startsWith("searchUsers")), "邮箱映射调用 GET /users");
        assertTrue(calls.stream().anyMatch(c -> c.startsWith("createBranch")), "建分支");
        assertTrue(calls.stream().anyMatch(c -> c.startsWith("commitFiles")), "Commits API 提交");
        assertTrue(calls.stream().anyMatch(c -> c.startsWith("createMergeRequest")), "建 MR");
        assertTrue(calls.stream().anyMatch(c -> c.startsWith("getCommit")), "回查 commit author");
        assertTrue(calls.stream().anyMatch(c -> c.startsWith("getMrApprovals")), "approve 状态回查");
    }
}
