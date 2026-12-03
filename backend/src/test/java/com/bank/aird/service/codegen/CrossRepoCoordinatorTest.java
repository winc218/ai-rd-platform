package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.codegen.CrossRepoSubmitResponse;
import com.bank.aird.dto.codegen.RepoDependencyCreateRequest;
import com.bank.aird.dto.codegen.RepoDependencyVO;
import com.bank.aird.dto.codegen.RepoReleaseGateVO;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.DepStatus;
import com.bank.aird.enums.DependencyType;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.identity.GitCredentialService;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.bank.aird.support.PlatformPush;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T05 跨仓库协调（Mock GitLab）：
 * 统一提交组（{@code xrepoGroupId} 一致）/ MR 互带（第二次回填生效）/ 变更依赖联动（SYNCED）/
 * 放行门槛（STRICT 阻断 + 未就绪清单；全部就绪放行；INDEPENDENT 独立）/ 同需求重入 409。
 */
// 路径A 声明：本类断言的是「平台建分支/提交/建 MR」，能力保留、默认已关（见 PlatformPush）。
@TestPropertySource(properties = PlatformPush.ENABLED)
@SpringBootTest
@Transactional
class CrossRepoCoordinatorTest {

    @Autowired
    private CrossRepoCoordinator coordinator;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private CodeGenVerifyRecordRepository codeGenVerifyRecordRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private CodeGenConcurrencyService concurrencyService;
    @Autowired
    private GitCredentialService gitCredentialService;
    @Autowired
    private IdGenerator idGenerator;

    @BeforeEach
    void reset() {
        gitLabApiClient.resetMock();
        // T10：模式A 提交前须解析并强校验该仓库牵头人身份 → 为 dev 维护 Git 身份（并作为仓库负责人）；
        // P0 修复：默认路径A 须绑定个人凭据（默认凭据覆盖全部仓库），否则 fail-closed 阻断。
        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail("xrepo-leader@abc-bank.com");
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("xrepo-leader-git");
        User saved = userRepository.save(dev);
        gitCredentialService.bind(saved.getId(), null, GitCredentialType.PAT, "glpat-xrepo-abc123", null, null);
    }

    private Repo repo(String key) {
        User owner = userRepository.findByUsername("dev").orElseThrow();
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, owner.getId()));
    }

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-XREPO-" + r.getId());
        r.setTitle("跨仓库协调需求");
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
     * （{@code BusinessException.conflict("本需求还没有确认的特性故事…")}）。本类测的是跨仓库协调，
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

    private User dev() {
        return userRepository.findByUsername("dev").orElseThrow();
    }

    private String projectRef(Repo repo) {
        return repo.getProjectId() != null && !repo.getProjectId().isBlank()
                ? repo.getProjectId() : repo.getRepoKey();
    }

    @Test
    void crossRepoUnifiedSubmitGroupAndMrBackfill() {
        Repo backend = repo("xr-backend");
        Repo frontend = repo("xr-frontend");
        Repo batch = repo("xr-batch");
        Requirement req = requirement();
        link(req.getId(), backend.getId());
        link(req.getId(), frontend.getId());
        link(req.getId(), batch.getId());
        User dev = dev();

        CrossRepoSubmitResponse resp = coordinator.submitCrossRepo(req.getId(),
                List.of(backend.getId(), frontend.getId(), batch.getId()),
                CodeGenMode.PLATFORM, null, dev.getId(), dev.getName());

        // 统一提交组 id 一致
        assertEquals("XREQ-" + req.getId(), resp.xrepoGroupId());
        assertEquals(3, resp.tasks().size());
        for (CrossRepoSubmitResponse.RepoTaskItem item : resp.tasks()) {
            assertEquals(CodeGenStatus.REVIEWING.name(), item.status(), "模式A 收尾应到 REVIEWING");
            assertNotNull(item.mrIid());
        }
        // 放行门槛：全部就绪 → 放行
        assertTrue(resp.releaseGate().pass(), "全部涉及仓库就绪应放行");

        // MR 互带（第二次回填生效）：各 MR 描述含全部仓库的关联 MR 行
        List<Repo> repos = List.of(backend, frontend, batch);
        for (CrossRepoSubmitResponse.RepoTaskItem item : resp.tasks()) {
            Repo self = repos.stream().filter(r -> r.getId().equals(item.repoId())).findFirst().orElseThrow();
            String desc = gitLabApiClient.mockMrDescription(projectRef(self), item.mrIid());
            assertNotNull(desc, "MR 描述应已回填");
            for (Repo sibling : repos) {
                // 每个兄弟仓库的关联 MR 行都应在描述中（关联 MR 列表）
                assertTrue(desc.contains("@" + sibling.getRepoKey() + " MR !"),
                        "MR 描述应含关联 MR：" + sibling.getRepoKey() + "，实际=" + desc);
            }
            assertFalse(desc.contains("关联 MR 占位"), "占位文案应被回填替换：" + desc);
        }
    }

    @Test
    void strictGateBlocksUntilAllReposReadyThenPasses() {
        Repo r1 = repo("xr-g1");
        Repo r2 = repo("xr-g2");
        Repo r3 = repo("xr-g3");
        Requirement req = requirement();
        link(req.getId(), r1.getId());
        link(req.getId(), r2.getId());
        link(req.getId(), r3.getId());
        User dev = dev();

        // 只提交 1 个仓库 → STRICT 下未全就绪 → 阻断 + 清单
        CrossRepoSubmitResponse partial = coordinator.submitCrossRepo(req.getId(), List.of(r1.getId()),
                CodeGenMode.PLATFORM, null, dev.getId(), dev.getName());
        assertFalse(partial.releaseGate().pass(), "STRICT 下部分仓库未就绪应阻断");
        assertTrue(partial.releaseGate().notReadyRepos().contains(r2.getRepoKey()));
        assertTrue(partial.releaseGate().notReadyRepos().contains(r3.getRepoKey()));
        assertEquals("STRICT", partial.releaseGate().strategy());

        // 提交剩余仓库 → 全部就绪 → 放行
        coordinator.submitCrossRepo(req.getId(), List.of(r2.getId(), r3.getId()),
                CodeGenMode.PLATFORM, null, dev.getId(), dev.getName());
        RepoReleaseGateVO gate = coordinator.checkReleaseGate(req.getId());
        assertTrue(gate.pass(), "全部就绪后应放行");
        assertTrue(gate.notReadyRepos().isEmpty());
    }

    @Test
    void independentStrategyDoesNotBlock() {
        Repo r1 = repo("xr-i1");
        Repo r2 = repo("xr-i2");
        Requirement req = requirement();
        link(req.getId(), r1.getId());
        link(req.getId(), r2.getId());
        User dev = dev();

        // 仅提交 1 个仓库 + 需求级策略覆盖为 INDEPENDENT → 恒放行
        CrossRepoSubmitResponse resp = coordinator.submitCrossRepo(req.getId(), List.of(r1.getId()),
                CodeGenMode.PLATFORM, "INDEPENDENT", dev.getId(), dev.getName());
        assertEquals("INDEPENDENT", resp.strategy());
        assertTrue(resp.releaseGate().pass(), "INDEPENDENT 下各仓库独立，不统一阻断");
        assertTrue(coordinator.checkReleaseGate(req.getId()).pass(), "需求级覆盖应持久生效于进程内");
    }

    @Test
    void dependenciesSyncedAfterUnifiedSubmit() {
        Repo r1 = repo("xr-d1");
        Repo r2 = repo("xr-d2");
        Requirement req = requirement();
        link(req.getId(), r1.getId());
        link(req.getId(), r2.getId());
        User dev = dev();

        RepoDependencyVO dep = coordinator.addDependency(req.getId(),
                new RepoDependencyCreateRequest(r1.getId(), r2.getId(), DependencyType.API_CONTRACT,
                        "后端接口变更 → 前端需同步", "/api/v1/orders"), dev.getId());
        assertEquals(DepStatus.PENDING.name(), dep.status());

        coordinator.submitCrossRepo(req.getId(), List.of(r1.getId(), r2.getId()),
                CodeGenMode.PLATFORM, null, dev.getId(), dev.getName());

        List<RepoDependencyVO> deps = coordinator.listDependencies(req.getId());
        assertEquals(1, deps.size());
        assertEquals(DepStatus.SYNCED.name(), deps.get(0).status(), "统一提交后依赖应联动为 SYNCED");
        assertNotNull(deps.get(0).fromRepoKey());
        assertNotNull(deps.get(0).toRepoKey());
    }

    @Test
    void sameRequirementReentrantSubmitIs409() {
        Repo r1 = repo("xr-lock");
        Requirement req = requirement();
        link(req.getId(), r1.getId());
        User dev = dev();

        // 模拟并发：手动持锁（同 reqCode），再发起跨仓库统一提交 → 409
        CodeGenConcurrencyService.LockHandle held = concurrencyService.acquire("PLAN-X", req.getCode());
        try {
            BusinessException ex = assertThrows(BusinessException.class,
                    () -> coordinator.submitCrossRepo(req.getId(), List.of(r1.getId()),
                            CodeGenMode.PLATFORM, null, dev.getId(), dev.getName()));
            assertEquals(409, ex.getCode(), "同需求重入应 409");
        } finally {
            concurrencyService.release(held);
        }
        // 释放后可再次提交
        CrossRepoSubmitResponse ok = coordinator.submitCrossRepo(req.getId(), List.of(r1.getId()),
                CodeGenMode.PLATFORM, null, dev.getId(), dev.getName());
        assertNotNull(ok.xrepoGroupId());
    }

    @Test
    void modeBCrossRepoSubmissionStampsGroupId() {
        Repo r1 = repo("xr-b1");
        Repo r2 = repo("xr-b2");
        Requirement req = requirement();
        link(req.getId(), r1.getId());
        link(req.getId(), r2.getId());
        User dev = dev();

        CrossRepoSubmitResponse resp = coordinator.submitCrossRepo(req.getId(),
                List.of(r1.getId(), r2.getId()), CodeGenMode.LOCAL, null, dev.getId(), dev.getName());
        assertEquals("XREQ-" + req.getId(), resp.xrepoGroupId());
        assertEquals(2, resp.tasks().size());
        // 模式B 任务统一提交组一致（初始 BLOCKED）；STRICT 下均未就绪 → 阻断
        for (CrossRepoSubmitResponse.RepoTaskItem item : resp.tasks()) {
            assertEquals(CodeGenStatus.BLOCKED.name(), item.status());
        }
        assertFalse(resp.releaseGate().pass(), "模式B 未 VERIFIED，STRICT 应阻断");
    }

    // ==================== 代码产物按人隔离（V52）之后的多产物口径 ====================

    /**
     * 造一条「产物归属明确」的任务行。
     *
     * <p>不复用 {@code submitCrossRepo}：那条路会真的调模型与建 MR，而这里要测的是
     * <b>读侧口径</b>——两份已经存在的产物，门槛认哪一份。</p>
     */
    private CodeGenTask artifact(Requirement req, Repo repo, User owner,
                                 CodeGenStatus status, String commitSha) {
        CodeGenTask t = new CodeGenTask();
        t.setId(idGenerator.nextId());
        t.setRequirementId(req.getId());
        t.setRepoId(repo.getId());
        t.setMode(CodeGenMode.PLATFORM);
        t.setStatus(status);
        t.setBranchName("feature/" + req.getCode());
        t.setCommitSha(commitSha);
        t.setOwnerId(owner.getId());
        t.setOwnerName(owner.getName());
        t.setCreatedAt(Instant.now());
        t.setUpdatedAt(Instant.now());
        return codeGenTaskRepository.saveAndFlush(t);
    }

    private void verifiedCommit(CodeGenTask task) {
        CodeGenVerifyRecord r = new CodeGenVerifyRecord();
        r.setId(idGenerator.nextId());
        r.setCodeGenTaskId(task.getId());
        r.setRepoId(task.getRepoId());
        r.setBranchName(task.getBranchName());
        r.setBranchExists(true);
        r.setCommitExists(true);
        r.setHeadCommit(task.getCommitSha());
        r.setChangedFileCount(3);
        r.setPassed(true);
        r.setAuthorEmail("xrepo-leader@abc-bank.com");
        r.setIdentityMatched(Boolean.TRUE);
        r.setVerifyTime(Instant.now());
        codeGenVerifyRecordRepository.saveAndFlush(r);
    }

    @Test
    @DisplayName("隔离后多产物：别人的新任务不许把「已核对提交」顶掉，且门槛要说出有几份")
    void multiOwnerArtifactsJudgeByStrongestBasis() {
        Repo r1 = repo("xr-multi");
        Requirement req = requirement();
        link(req.getId(), r1.getId());
        User dev = dev();
        User admin = userRepository.findByUsername("admin").orElseThrow();

        // dev 的产物：已提交、已核对通过，平台侧终态 FAILED（路径C：平台不推送）
        CodeGenTask devTask = artifact(req, r1, dev, CodeGenStatus.FAILED, "aaaaaaa1111");
        verifiedCommit(devTask);
        // admin 后来也在这个仓库发起了一次，id 更大，但什么都没提交
        artifact(req, r1, admin, CodeGenStatus.GENERATING, null);

        RepoReleaseGateVO gate = coordinator.checkReleaseGate(req.getId(), null);

        // ★ 改动前这里会取 id 最大的那条（admin 的 GENERATING）→ 判未就绪 → 阻断。
        //   隔离之后「最新」不再等于「本次交付」，这正是本用例要钉住的东西。
        assertTrue(gate.pass(), "已核对提交的那份产物应让仓库判就绪：" + gate.message());
        RepoReleaseGateVO.RepoReadinessItem item = gate.details().get(0);
        assertTrue(item.ready());
        assertEquals("VERIFIED_COMMIT", item.basis(), "就绪依据要说清是哪一档：" + item.basisLabel());
        assertTrue(item.basisLabel().contains("aaaaaaa1"), "依据里要带提交短 sha：" + item.basisLabel());
        assertEquals(2, item.artifactCount(), "两份产物并存要如实摊出来");
        assertTrue(gate.message().contains("多份产物"),
                "多份并存时结论页必须说出来，否则「就绪」看起来像只有一份：" + gate.message());
    }

    @Test
    @DisplayName("多产物但一份都没核对 → 阻断，不许拿「有提交 sha」当放行依据")
    void multiArtifactsWithoutVerificationStillBlock() {
        Repo r1 = repo("xr-multi2");
        Requirement req = requirement();
        link(req.getId(), r1.getId());

        // 只是声明了提交，没有任何核对结论
        artifact(req, r1, dev(), CodeGenStatus.FAILED, "bbbbbbb2222");

        RepoReleaseGateVO gate = coordinator.checkReleaseGate(req.getId(), null);

        assertFalse(gate.pass(), "「人说提交了」不等于「平台查过」：" + gate.message());
        assertEquals("COMMIT_DECLARED", gate.details().get(0).basis());
        assertTrue(gate.message().contains("就绪定义"),
                "阻断文案要把当前口径复述出来，人才知道该去补什么：" + gate.message());
    }
}
