package com.bank.aird.service.codegen;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模式B author 校验（T09，防冒名，对齐 07 §20）：author 与登记牵头人一致方放行，否则回查失败。
 */
@SpringBootTest
@Transactional
class ModeBAuthorConsistencyTest {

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
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private IdGenerator idGenerator;

    private User leader() {
        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail("author-leader@abc-bank.com");
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("author-leader-git");
        return userRepository.save(dev);
    }

    private Repo repo(String key, User owner) {
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, owner == null ? null : owner.getId()));
    }

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-AUTHOR-" + r.getId());
        r.setTitle("author 校验需求");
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

    private String projectRef(Repo repo) {
        return repo.getProjectId() != null && !repo.getProjectId().isBlank()
                ? repo.getProjectId() : repo.getRepoKey();
    }

    @Test
    void matchingAuthorPassesAndEntersClaimGate() {
        User leader = leader();
        Repo repo = repo("author-ok", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName()).get(0);
        String branch = "feature/" + req.getCode();
        coordinator.registerBranch(task.getId(), branch, leader.getId(), leader.getName());

        // author == 登记牵头人
        gitLabApiClient.simulateMockCommit(projectRef(repo), "sha-author-ok", branch,
                "张开发", "author-leader@abc-bank.com", "张开发", "author-leader@abc-bank.com",
                "feat: ok", List.of("a/A.java"));
        gitLabApiClient.simulateMockBranch(projectRef(repo), branch, "sha-author-ok");

        CodeGenTask verified = coordinator.confirmLocal(task.getId(), branch, leader.getId(), leader.getName());
        assertEquals(CodeGenStatus.VERIFIED, verified.getStatus());
        assertTrue(verified.getGitlabVerified());
        // 回查通过后进入认领卡点（卡点⑥）
        assertEquals(ClaimStatus.WAIT_APPROVE, verified.getClaimStatus());
        assertFalse(verified.getClaimed());

        CodeGenVerifyRecord record = verifyRecordRepository
                .findByCodeGenTaskIdOrderByVerifyTimeDesc(task.getId()).get(0);
        assertTrue(record.getPassed());
        assertEquals(Boolean.TRUE, record.getIdentityMatched());
    }

    @Test
    void mismatchedAuthorBlocksVerify() {
        User leader = leader();
        Repo repo = repo("author-bad", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName()).get(0);
        String branch = "feature/" + req.getCode();
        coordinator.registerBranch(task.getId(), branch, leader.getId(), leader.getName());

        // author != 登记牵头人（冒名）
        gitLabApiClient.simulateMockCommit(projectRef(repo), "sha-author-bad", branch,
                "李冒名", "hacker@evil.com", "李冒名", "hacker@evil.com",
                "feat: fake", List.of("a/A.java"));
        gitLabApiClient.simulateMockBranch(projectRef(repo), branch, "sha-author-bad");

        CodeGenTask failed = coordinator.confirmLocal(task.getId(), branch, leader.getId(), leader.getName());
        assertEquals(CodeGenStatus.BLOCKED_VERIFY_FAILED, failed.getStatus(), "author 不一致不得放行");
        assertFalse(failed.getGitlabVerified());

        CodeGenVerifyRecord record = verifyRecordRepository
                .findByCodeGenTaskIdOrderByVerifyTimeDesc(task.getId()).get(0);
        assertFalse(record.getPassed());
        assertEquals(Boolean.FALSE, record.getIdentityMatched());
        assertEquals("hacker@evil.com", record.getAuthorEmail());
        assertTrue(record.getIdentityMismatchReason().contains("author-leader@abc-bank.com"));
    }

    // ---------- P1-1：null 分支（无法完成 author 校验）必须 fail-closed 阻断 ----------

    /** 分支 + commit + 非空 diff 均满足，便于隔离验证「identityMatched == null」这一唯一失败因素。 */
    private void mockPushed(Repo repo, String branch, String sha, String authorEmail) {
        gitLabApiClient.simulateMockCommit(projectRef(repo), sha, branch,
                "作者", authorEmail, "作者", authorEmail, "feat: x", List.of("a/A.java"));
        gitLabApiClient.simulateMockBranch(projectRef(repo), branch, sha);
    }

    @Test
    void unresolvedLeaderBlocksVerifyFailClosed() {
        // 牵头人未解析：仓库无 owner 且无 RepoLeader 记录（leaderId == null）
        Repo repo = repo("author-noleader", null);
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        User operator = userRepository.findByUsername("dev").orElseThrow();

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                operator.getId(), operator.getName()).get(0);
        assertNull(task.getLeaderId(), "牵头人应未解析（leaderId 为空）");
        String branch = "feature/" + req.getCode();
        coordinator.registerBranch(task.getId(), branch, operator.getId(), operator.getName());
        mockPushed(repo, branch, "sha-noleader", "anyone@abc-bank.com");

        CodeGenTask failed = coordinator.confirmLocal(task.getId(), branch, operator.getId(), operator.getName());
        assertEquals(CodeGenStatus.BLOCKED_VERIFY_FAILED, failed.getStatus(),
                "牵头人未解析时必须 fail-closed 阻断（不得 null 视为放行）");
        assertFalse(failed.getGitlabVerified());

        CodeGenVerifyRecord record = verifyRecordRepository
                .findByCodeGenTaskIdOrderByVerifyTimeDesc(task.getId()).get(0);
        assertFalse(record.getPassed());
        assertNull(record.getIdentityMatched(), "无法校验时 identityMatched 应为 null");
        assertTrue(record.getIdentityMismatchReason().contains("牵头人未解析"));
    }

    @Test
    void nonexistentLeaderUserBlocksVerifyFailClosed() {
        // 用户不存在：task.leaderId 指向一个不存在的用户
        User owner = userRepository.findByUsername("dev").orElseThrow();
        Repo repo = repo("author-ghost", owner);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                owner.getId(), owner.getName()).get(0);
        task.setLeaderId(999_999_999_999L);
        codeGenTaskRepository.save(task);

        String branch = "feature/" + req.getCode();
        coordinator.registerBranch(task.getId(), branch, owner.getId(), owner.getName());
        mockPushed(repo, branch, "sha-ghost", "ghost@abc-bank.com");

        CodeGenTask failed = coordinator.confirmLocal(task.getId(), branch, owner.getId(), owner.getName());
        assertEquals(CodeGenStatus.BLOCKED_VERIFY_FAILED, failed.getStatus(),
                "牵头人用户不存在时必须 fail-closed 阻断");
        assertFalse(failed.getGitlabVerified());

        CodeGenVerifyRecord record = verifyRecordRepository
                .findByCodeGenTaskIdOrderByVerifyTimeDesc(task.getId()).get(0);
        assertFalse(record.getPassed());
        assertNull(record.getIdentityMatched());
        assertTrue(record.getIdentityMismatchReason().contains("牵头人不存在"));
    }

    @Test
    void leaderWithoutGitEmailBlocksVerifyFailClosed() {
        // 牵头人未配 gitEmail：无法比对 author（identityMatched 保持 null）
        User leader = userRepository.findByUsername("dev").orElseThrow();
        leader.setGitName("无邮箱牵头人");
        leader.setGitEmail(null);
        leader.setGitEmailVerified(false);
        leader.setGitAccountRef("no-email-git");
        leader = userRepository.save(leader);

        Repo repo = repo("author-noemail", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName()).get(0);
        String branch = "feature/" + req.getCode();
        coordinator.registerBranch(task.getId(), branch, leader.getId(), leader.getName());
        mockPushed(repo, branch, "sha-noemail", "noemail@abc-bank.com");

        CodeGenTask failed = coordinator.confirmLocal(task.getId(), branch, leader.getId(), leader.getName());
        assertEquals(CodeGenStatus.BLOCKED_VERIFY_FAILED, failed.getStatus(),
                "牵头人无 gitEmail 时必须 fail-closed 阻断");
        assertFalse(failed.getGitlabVerified());

        CodeGenVerifyRecord record = verifyRecordRepository
                .findByCodeGenTaskIdOrderByVerifyTimeDesc(task.getId()).get(0);
        assertFalse(record.getPassed());
        assertNull(record.getIdentityMatched());
        assertTrue(record.getIdentityMismatchReason().contains("git 邮箱"));
    }
}
