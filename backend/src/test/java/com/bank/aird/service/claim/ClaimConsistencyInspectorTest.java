package com.bank.aird.service.claim;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.claim.ConsistencyCheckResultVO;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 认领一致性巡检（T08，§18.8.2）：不一致告警留痕 + 「未认领却已合并」绕过检测。
 */
// 路径A 声明：本类断言的是「平台建分支/提交/建 MR」，能力保留、默认已关（见 PlatformPush）。
@TestPropertySource(properties = PlatformPush.ENABLED)
@SpringBootTest
@Transactional
class ClaimConsistencyInspectorTest {

    @Autowired
    private PlatformGenCoordinator platformGenCoordinator;
    @Autowired
    private ClaimConsistencyInspector claimConsistencyInspector;
    @Autowired
    private CodeGenClaimService codeGenClaimService;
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
    private UserRepository userRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private GitCredentialService gitCredentialService;
    @Autowired
    private IdGenerator idGenerator;

    private User leader() {
        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail("consistency-leader@abc-bank.com");
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("consistency-leader-git");
        User saved = userRepository.save(dev);
        // P0 修复：默认路径A 须绑定个人凭据，否则 fail-closed 阻断（默认凭据覆盖全部仓库）
        gitCredentialService.bind(saved.getId(), null, GitCredentialType.PAT, "glpat-consistency-abc", null, null);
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
        r.setCode("REQ-INSPECT-" + r.getId());
        r.setTitle("巡检需求");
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
    void detectsBypassWhenUnclaimedButMerged() {
        User leader = leader();
        Repo repo = repo("inspect-bypass", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        List<CodeGenTask> tasks = platformGenCoordinator.run(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName());
        Long taskId = tasks.get(0).getId();

        // 未认领却直接在 GitLab 合并（绕过平台）
        gitLabApiClient.simulateMockMrMerged(projectRef(repo), tasks.get(0).getMrIid());

        ConsistencyCheckResultVO result = claimConsistencyInspector.run(req.getId(), null);
        assertTrue(result.bypassDetected(), "应检测到「未认领却已合并」绕过");
        assertTrue(result.inconsistentCount() >= 1);
        assertTrue(result.findings().stream().anyMatch(ConsistencyCheckResultVO.Finding::bypass));
        assertFalse(codeGenTaskRepository.findById(taskId).orElseThrow().getClaimed(),
                "任务应仍未认领");
    }

    @Test
    void detectsMismatchWhenClaimedButGitLabUnapproved() {
        User leader = leader();
        Repo repo = repo("inspect-mismatch", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        List<CodeGenTask> tasks = platformGenCoordinator.run(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName());
        Long taskId = tasks.get(0).getId();

        // 先认领，再撤销 approve（GitLab 侧回退）→ 平台已认领但 GitLab 未 approve
        gitLabApiClient.simulateMockMrApprove(projectRef(repo), tasks.get(0).getMrIid(),
                List.of("consistency-leader-git"));
        codeGenClaimService.refreshClaim(taskId, CodeGenClaimService.SRC_MANUAL);
        gitLabApiClient.simulateMockMrUnapprove(projectRef(repo), tasks.get(0).getMrIid());

        ConsistencyCheckResultVO result = claimConsistencyInspector.run(req.getId(), null);
        assertTrue(result.inconsistentCount() >= 1);
        assertTrue(result.findings().stream()
                .anyMatch(f -> f.issue().contains("平台已认领")));
    }
}
