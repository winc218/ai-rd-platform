package com.bank.aird.service.claim;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.claim.ClaimDetailVO;
import com.bank.aird.dto.claim.RequirementClaimsVO;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.StageAction;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.StageConfirmService;
import com.bank.aird.service.StateMachineService;
import com.bank.aird.service.codegen.PlatformGenCoordinator;
import com.bank.aird.service.identity.GitCredentialService;
import com.bank.aird.service.repo.RepoService;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 认领全链路（T08）：进入卡点 → 门禁阻断 → 回查感知 approve → 认领放行 / 归属异常。
 *
 * <p>模式下模式A 与模式B 共用同一套卡点（此处以模式A 全链路驱动）。</p>
 */
// 路径A 声明：本类断言的是「平台建分支/提交/建 MR」，能力保留、默认已关（见 PlatformPush）。
@TestPropertySource(properties = PlatformPush.ENABLED)
@SpringBootTest
@Transactional
class CodeGenClaimServiceTest {

    @Autowired
    private PlatformGenCoordinator platformGenCoordinator;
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
    private RepoService repoService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private StageApprovalRepository stageApprovalRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private GitCredentialService gitCredentialService;
    @Autowired
    private IdGenerator idGenerator;

    /** 以种子用户 dev 作为牵头人（有 DEVELOPER 角色），补齐其 Git 身份（并绑定个人凭据 → 路径A）。 */
    private User leader() {
        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail("claim-leader@abc-bank.com");
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("claim-leader-git");
        User saved = userRepository.save(dev);
        // P0 修复：默认路径A 须绑定个人凭据，否则 fail-closed 阻断（绑定默认凭据覆盖全部仓库）
        gitCredentialService.bind(saved.getId(), null, GitCredentialType.PAT, "glpat-claim-abc123", null, null);
        return saved;
    }

    private Repo repo(String key, User owner) {
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, owner.getId()));
    }

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-CLAIM-" + r.getId());
        r.setTitle("认领需求");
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

    @Test
    void claimFlowReleasesStage6AfterApprove() {
        User leader = leader();
        Repo repo = repo("claim-ok", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        List<CodeGenTask> tasks = platformGenCoordinator.run(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName());
        Long taskId = tasks.get(0).getId();

        // 进入认领卡点：WAIT_APPROVE
        ClaimDetailVO detail = codeGenClaimService.detail(taskId);
        assertEquals(ClaimStatus.WAIT_APPROVE.name(), detail.claimStatus());
        assertFalse(detail.claimed());

        // 门禁：未认领 → 阻断进入阶段⑥
        Requirement reloaded = requirementRepository.findById(req.getId()).orElseThrow();
        assertEquals(RequirementStatus.CODE_GEN_REVIEWING, reloaded.getStatus());
        ClaimBlockedException blocked = assertThrows(ClaimBlockedException.class,
                () -> stateMachineService.transition(reloaded, RequirementStatus.UNIT_TEST_VERIFYING,
                        null, "AI", "TEST", null));
        assertFalse(blocked.getUnclaimed().isEmpty());

        // 模拟牵头人在 GitLab approve → 手动回查 → 认领放行
        gitLabApiClient.simulateMockMrApprove(projectRef(repo), tasks.get(0).getMrIid(),
                List.of("claim-leader-git"));
        ClaimDetailVO claimed = codeGenClaimService.refreshClaim(taskId, CodeGenClaimService.SRC_MANUAL);
        assertEquals(ClaimStatus.CLAIMED.name(), claimed.claimStatus());
        assertTrue(claimed.claimed());
        assertEquals(leader.getId(), claimed.claimedBy());

        // 卡点⑥ 通过 = StageApproval(action=APPROVE) 留痕
        assertTrue(stageApprovalRepository.findTopByRequirementIdAndStageAndActionOrderByOperateTimeDescIdDesc(
                req.getId(), StageConfirmService.CODE_REVIEW_APPROVE, StageAction.APPROVE).isPresent());

        // 全部认领 → 自动进入 8 阶段⑥ UNIT_TEST_VERIFY
        assertEquals(RequirementStatus.UNIT_TEST_VERIFYING,
                requirementRepository.findById(req.getId()).orElseThrow().getStatus());
        assertTrue(claimGate.isSatisfied(req.getId()));
    }

    @Test
    void approverMismatchRaisesClaimException() {
        User leader = leader();
        Repo repo = repo("claim-bad", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        List<CodeGenTask> tasks = platformGenCoordinator.run(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName());
        Long taskId = tasks.get(0).getId();

        // 非牵头人 approve → 归属不匹配 → CLAIM_EXCEPTION（#57=A）
        gitLabApiClient.simulateMockMrApprove(projectRef(repo), tasks.get(0).getMrIid(),
                List.of("someone-else"));
        ClaimDetailVO detail = codeGenClaimService.refreshClaim(taskId, CodeGenClaimService.SRC_WEBHOOK);
        assertEquals(ClaimStatus.CLAIM_EXCEPTION.name(), detail.claimStatus());
        assertFalse(detail.claimed());
        // 需求仍停在 ⑤（未放行）
        assertEquals(RequirementStatus.CODE_GEN_REVIEWING,
                requirementRepository.findById(req.getId()).orElseThrow().getStatus());

        // 管理员处置 REWAIT 后重新等待
        ClaimDetailVO rewound = codeGenClaimService.disposeException(taskId, "REWAIT", "确认误操作",
                leader.getId(), leader.getName());
        assertEquals(ClaimStatus.WAIT_APPROVE.name(), rewound.claimStatus());
    }

    @Test
    void multiRepoStrictGateBlocksUntilAllClaimed() {
        User leader = leader();
        Repo repoA = repo("claim-multi-a", leader);
        Repo repoB = repo("claim-multi-b", leader);
        Requirement req = requirement();
        link(req.getId(), repoA.getId());
        link(req.getId(), repoB.getId());

        List<CodeGenTask> tasks = platformGenCoordinator.run(req.getId(),
                List.of(repoA.getId(), repoB.getId()), leader.getId(), leader.getName());
        assertEquals(2, tasks.size());

        CodeGenTask taskA = tasks.stream().filter(t -> t.getRepoId().equals(repoA.getId())).findFirst().orElseThrow();
        CodeGenTask taskB = tasks.stream().filter(t -> t.getRepoId().equals(repoB.getId())).findFirst().orElseThrow();

        // 认领 A
        gitLabApiClient.simulateMockMrApprove(projectRef(repoA), taskA.getMrIid(), List.of("claim-leader-git"));
        codeGenClaimService.refreshClaim(taskA.getId(), CodeGenClaimService.SRC_MANUAL);

        RequirementClaimsVO vo = codeGenClaimService.claimsOfRequirement(req.getId());
        assertEquals(2, vo.totalCount());
        assertEquals(1, vo.claimedCount());
        assertFalse(vo.gateSatisfied(), "存在未认领仓库时门槛不满足（#59=A 严格全仓库）");
        assertEquals(RequirementStatus.CODE_GEN_REVIEWING,
                requirementRepository.findById(req.getId()).orElseThrow().getStatus());

        // 认领 B → 全部认领 → 放行
        gitLabApiClient.simulateMockMrApprove(projectRef(repoB), taskB.getMrIid(), List.of("claim-leader-git"));
        codeGenClaimService.refreshClaim(taskB.getId(), CodeGenClaimService.SRC_MANUAL);
        assertTrue(claimGate.isSatisfied(req.getId()));
        assertEquals(RequirementStatus.UNIT_TEST_VERIFYING,
                requirementRepository.findById(req.getId()).orElseThrow().getStatus());
    }

    @Test
    void refreshIsIdempotentAfterClaimed() {
        User leader = leader();
        Repo repo = repo("claim-idem", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        List<CodeGenTask> tasks = platformGenCoordinator.run(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName());
        Long taskId = tasks.get(0).getId();

        gitLabApiClient.simulateMockMrApprove(projectRef(repo), tasks.get(0).getMrIid(),
                List.of("claim-leader-git"));
        codeGenClaimService.refreshClaim(taskId, CodeGenClaimService.SRC_MANUAL);
        Instant approvedAt = codeGenTaskRepository.findById(taskId).orElseThrow().getApprovedAt();

        // 再次回查：已认领 → 幂等，不重复写 approve 记录、不改 approve 时间
        codeGenClaimService.refreshClaim(taskId, CodeGenClaimService.SRC_POLLING);
        CodeGenTask after = codeGenTaskRepository.findById(taskId).orElseThrow();
        assertEquals(approvedAt, after.getApprovedAt());
        assertEquals(CodeGenStatus.REVIEWING, after.getStatus());
        assertEquals(1, codeGenClaimService.approvalRecords(taskId).size());
    }
}
