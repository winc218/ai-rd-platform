package com.bank.aird.service.codegen;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T05 模式B 全链路（含收尾）：
 * 通过路径 {@code BLOCKED → WAIT_REGISTER → WAIT_MANUAL_CONFIRM → VERIFYING → VERIFIED}；
 * 失败路径 {@code VERIFYING → BLOCKED_VERIFY_FAILED → WAIT_REGISTER}（可重新登记）。
 */
@SpringBootTest
@Transactional
class LocalAgentGenCoordinatorFlowTest {

    @Autowired
    private LocalAgentGenCoordinator coordinator;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private IdGenerator idGenerator;

    @BeforeEach
    void reset() {
        gitLabApiClient.resetMock();
    }

    private Repo repo(String key) {
        return repo(key, null);
    }

    private Repo repo(String key, User owner) {
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, owner == null ? null : owner.getId()));
    }

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-LOCALFLOW-" + r.getId());
        r.setTitle("本地生成分支流");
        r.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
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
    void modeBSuccessChainIncludesWaitRegister() {
        // P1-1 fail-closed：放行要求可解析牵头人且 author 与其 gitEmail 一致
        User dev = dev();
        dev.setGitName("张开发");
        dev.setGitEmail("dev@bank.com");
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("dev-git");
        dev = userRepository.save(dev);
        Repo repo = repo("flow-ok", dev);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        // BLOCKED（PENDING → MODE_SELECTED → BLOCKED 于 start 内部完成）
        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                dev.getId(), dev.getName()).get(0);
        assertEquals(CodeGenStatus.BLOCKED, task.getStatus());

        // BLOCKED → WAIT_REGISTER（进入登记环节）
        task = coordinator.registerBranch(task.getId(), null, dev.getId(), dev.getName());
        assertEquals(CodeGenStatus.WAIT_REGISTER, task.getStatus(), "应进入登记环节 WAIT_REGISTER");

        // WAIT_REGISTER → WAIT_MANUAL_CONFIRM（登记分支名并声明已 push）
        String branch = "feature/" + req.getCode();
        task = coordinator.registerBranch(task.getId(), branch, dev.getId(), dev.getName());
        assertEquals(CodeGenStatus.WAIT_MANUAL_CONFIRM, task.getStatus());

        // 模拟本地 Agent 已 push（Mock GitLab 登记分支与 commit）
        String sha = "sha-flow-1";
        gitLabApiClient.simulateMockCommit(projectRef(repo), sha, branch,
                "张开发", "dev@bank.com", "张开发", "dev@bank.com", "feat: local", List.of("a/A.java"));
        gitLabApiClient.simulateMockBranch(projectRef(repo), branch, sha);

        // WAIT_MANUAL_CONFIRM → VERIFYING → VERIFIED（放行唯一依据 = 回查通过）
        CodeGenTask verified = coordinator.confirmLocal(task.getId(), branch, dev.getId(), dev.getName());
        assertEquals(CodeGenStatus.VERIFIED, verified.getStatus());
        assertTrue(verified.getGitlabVerified());

        // 边界：需求仍停留 ⑤ CODE_GEN_REVIEWING（不自动进 ⑦）
        assertEquals(RequirementStatus.CODE_GEN_REVIEWING,
                requirementRepository.findById(req.getId()).orElseThrow().getStatus());
    }

    @Test
    void modeBFailureReturnsToWaitRegister() {
        Repo repo = repo("flow-fail");
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        User dev = dev();

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                dev.getId(), dev.getName()).get(0);
        task = coordinator.registerBranch(task.getId(), null, dev.getId(), dev.getName());
        assertEquals(CodeGenStatus.WAIT_REGISTER, task.getStatus());

        String branch = "feature/" + req.getCode();
        task = coordinator.registerBranch(task.getId(), branch, dev.getId(), dev.getName());
        assertEquals(CodeGenStatus.WAIT_MANUAL_CONFIRM, task.getStatus());

        // 未 push（Mock 无该分支）→ VERIFYING → BLOCKED_VERIFY_FAILED
        CodeGenTask failed = coordinator.confirmLocal(task.getId(), branch, dev.getId(), dev.getName());
        assertEquals(CodeGenStatus.BLOCKED_VERIFY_FAILED, failed.getStatus());
        assertFalse(failed.getGitlabVerified());

        // BLOCKED_VERIFY_FAILED → WAIT_REGISTER（可重新登记）
        CodeGenTask back = coordinator.registerBranch(failed.getId(), null, dev.getId(), dev.getName());
        assertEquals(CodeGenStatus.WAIT_REGISTER, back.getStatus(), "失败态应可退回 WAIT_REGISTER");

        // 重新登记分支 → WAIT_MANUAL_CONFIRM（registerBranch 接受 BLOCKED_VERIFY_FAILED 为合法前置态）
        CodeGenTask reRegistered = coordinator.registerBranch(failed.getId(), branch + "-v2",
                dev.getId(), dev.getName());
        assertEquals(CodeGenStatus.WAIT_MANUAL_CONFIRM, reRegistered.getStatus());
    }
}
