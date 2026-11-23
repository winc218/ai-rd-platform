package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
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
import com.bank.aird.enums.StageAction;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.StageConfirmService;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模式B：阻断 → 登记 → 手动确认（仅到 VERIFYING）→ 回查（放行唯一依据）→ 通过放行 / 失败退回。
 */
@SpringBootTest
@Transactional
class LocalAgentGenCoordinatorTest {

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
    private CodeGenVerifyRecordRepository verifyRecordRepository;
    @Autowired
    private StageApprovalRepository stageApprovalRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private IdGenerator idGenerator;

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
        r.setCode("REQ-LOCAL-" + r.getId());
        r.setTitle("本地生成需求");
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
    void blockedThenVerifiedAndReleasedOnGitLabCheck() {
        // P1-1 fail-closed：放行要求可解析牵头人且 author 与其 gitEmail 一致
        User dev = dev();
        dev.setGitName("张开发");
        dev.setGitEmail("dev@bank.com");
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("dev-git");
        dev = userRepository.save(dev);
        Repo repo = repo("local-ok", dev);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName()).get(0);
        assertEquals(CodeGenStatus.BLOCKED, task.getStatus(), "模式B 应先阻断");
        assertFalse(task.getGitlabVerified());

        String branch = "feature/" + req.getCode();
        task = coordinator.registerBranch(task.getId(), branch, dev.getId(), dev.getName());
        assertEquals(CodeGenStatus.WAIT_MANUAL_CONFIRM, task.getStatus());

        // 模拟用户本地 Agent 已 push（Mock GitLab 登记分支与 commit）
        String sha = "sha-ok-1";
        gitLabApiClient.simulateMockCommit(projectRef(repo), sha, branch,
                "张开发", "dev@bank.com", "张开发", "dev@bank.com", "feat: local", List.of("a/A.java"));
        gitLabApiClient.simulateMockBranch(projectRef(repo), branch, sha);

        // 手动确认 → 仅推进到 VERIFYING 并触发回查 → 通过放行
        CodeGenTask verified = coordinator.confirmLocal(task.getId(), branch, dev.getId(), dev.getName());
        assertEquals(CodeGenStatus.VERIFIED, verified.getStatus(), "回查通过应放行");
        assertTrue(verified.getGitlabVerified(), "唯一放行依据 = gitlabVerified=true");

        // 回查记录（审计）
        var records = verifyRecordRepository.findByCodeGenTaskIdOrderByVerifyTimeDesc(task.getId());
        assertEquals(1, records.size());
        assertTrue(records.get(0).getPassed());

        // StageApproval 留痕（复用既有卡点机制）
        assertTrue(stageApprovalRepository.findTopByRequirementIdAndStageAndActionOrderByOperateTimeDescIdDesc(
                req.getId(), StageConfirmService.LOCAL_CODE_GEN_CONFIRM, StageAction.APPROVE).isPresent());
    }

    @Test
    void verifyFailureBlocksAndAllowsReRegister() {
        Repo repo = repo("local-fail");
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        User dev = dev();

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName()).get(0);
        String branch = "feature/" + req.getCode();
        task = coordinator.registerBranch(task.getId(), branch, dev.getId(), dev.getName());
        assertEquals(CodeGenStatus.WAIT_MANUAL_CONFIRM, task.getStatus());

        // 未 push（Mock 中无该分支）→ 回查失败 → 阻断
        CodeGenTask failed = coordinator.confirmLocal(task.getId(), branch, dev.getId(), dev.getName());
        assertEquals(CodeGenStatus.BLOCKED_VERIFY_FAILED, failed.getStatus());
        assertFalse(failed.getGitlabVerified());

        // 失败后可重回登记
        CodeGenTask reRegistered = coordinator.registerBranch(failed.getId(), branch + "-v2",
                dev.getId(), dev.getName());
        assertEquals(CodeGenStatus.WAIT_MANUAL_CONFIRM, reRegistered.getStatus());
    }

    @Test
    void confirmLocalRejectsMismatchedBranchName() {
        Repo repo = repo("local-mismatch");
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        User dev = dev();

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName()).get(0);
        String branch = "feature/" + req.getCode();
        task = coordinator.registerBranch(task.getId(), branch, dev.getId(), dev.getName());
        assertEquals(CodeGenStatus.WAIT_MANUAL_CONFIRM, task.getStatus());

        final Long taskId = task.getId();
        // branchName 与登记值不一致 → 拒绝（提示应重走登记），且任务状态不变
        BusinessException ex = assertThrows(BusinessException.class,
                () -> coordinator.confirmLocal(taskId, "feature/not-registered", dev.getId(), dev.getName()));
        assertEquals(409, ex.getCode());
        assertEquals(CodeGenStatus.WAIT_MANUAL_CONFIRM,
                coordinator.getOrThrow(taskId).getStatus(), "不一致时不应推进状态");
    }
}
