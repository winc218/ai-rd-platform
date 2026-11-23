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
import com.bank.aird.repository.CodeGenTaskRepository;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 基线<b>落库与接线</b>（V37）：任务创建时记 {@code base_ref/base_sha}，回查真的按它比较。
 *
 * <p>本类补的是「服务层判定对」证明不了的那部分：</p>
 * <ol>
 *   <li><b>任务行上真的写了基线</b>（别只加字段不写值——本仓有过「列建了、字段加了、没人 set」的先例）；</li>
 *   <li><b>回查真的用了它</b>：同样一条 feature 分支，有基线且「head == 基线」→ 不通过；
 *       这与改前「在默认分支上回查也能通过」正好相反，是本单的行为变化点；</li>
 *   <li><b>取不到基线不让创建失败</b>（判据 6）：默认分支读不到时任务照建，base_sha 为空，
 *       回查退化并如实写「未记录基线」。</li>
 * </ol>
 */
@SpringBootTest
@Transactional
class BaselineRecordedOnTaskTest {

    private static final String BASE_SHA = "aaaa1111bbbb2222cccc3333dddd4444eeee5555";
    private static final String FEATURE_SHA = "1234abcd5678ef9012345678abcdef9012345678";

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
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private IdGenerator idGenerator;

    // ---------- 夹具 ----------

    private User leader(String email) {
        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail(email);
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("baseline-git");
        return userRepository.save(dev);
    }

    private Repo repo(String key, User owner) {
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, owner == null ? null : owner.getId()));
    }

    private Requirement requirement(String tag) {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-BASE-" + tag + "-" + r.getId());
        r.setTitle("基线落库用例 " + tag);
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

    // ---------- 判据 6 + 基线落库 ----------

    @Test
    void baselineIsRecordedOnTaskWhenDefaultBranchIsReadable() {
        User leader = leader("baseline-ok@abc-bank.com");
        Repo repo = repo("baseline-ok", leader);
        // 默认分支 main 在 A 点可读 → 任务行上应记下（ref=main, sha=A）
        gitLabApiClient.simulateMockBranch(projectRef(repo), "main", BASE_SHA);
        Requirement req = requirement("ok");
        link(req.getId(), repo.getId());

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName()).get(0);

        assertEquals("main", task.getBaseRef(), "要记下基线分支名（文案/排障用）");
        assertEquals(BASE_SHA, task.getBaseSha(), "要记下创建那一刻的 HEAD（不能用会移动的当前 HEAD）");
    }

    @Test
    void missingDefaultBranchStillCreatesTaskAndVerifyFallsBack() {
        // 默认分支 main 在 mock 里没登记 → getBranch 返回 exists=false → 基线取不到
        User leader = leader("baseline-missing@abc-bank.com");
        Repo repo = repo("baseline-missing", leader);
        Requirement req = requirement("missing");
        link(req.getId(), repo.getId());

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName()).get(0);

        assertEquals("main", task.getBaseRef(), "ref 仍要写下来（用户要知道本该跟谁比）");
        assertNull(task.getBaseSha(), "HEAD 读不到就是空——不许编一个，也不许让任务创建失败");

        // 任务照常走完登记 → 回查；回查退化到「按提交变更数判定」并写明未记录基线
        String branch = "feature/" + req.getCode();
        coordinator.registerBranch(task.getId(), branch, leader.getId(), leader.getName());
        gitLabApiClient.simulateMockCommit(projectRef(repo), FEATURE_SHA, branch,
                "张开发", "baseline-missing@abc-bank.com", "张开发", "baseline-missing@abc-bank.com",
                "feat: x", List.of("a/A.java"));

        CodeGenTask verified = coordinator.confirmLocal(task.getId(), branch, leader.getId(), leader.getName());

        assertEquals(CodeGenStatus.VERIFIED, verified.getStatus(),
                "取不到基线不该让整条链断掉（退化口径下该提交有 1 个文件变更）");
        String reason = codeGenTaskRepository.findById(task.getId()).orElseThrow().getVerifyReason();
        assertNotNull(reason);
        assertTrue(reason.contains("未记录基线"), "必须自报口径，不能读起来像比较过基线：" + reason);
    }

    // ---------- 行为变化：同样的分支，有基线时就判「没有差异」 ----------

    @Test
    void branchAtBaseIsRejectedEvenThoughTheCommitItselfChangedFiles() {
        User leader = leader("baseline-atbase@abc-bank.com");
        Repo repo = repo("baseline-atbase", leader);
        gitLabApiClient.simulateMockBranch(projectRef(repo), "main", BASE_SHA);
        Requirement req = requirement("atbase");
        link(req.getId(), repo.getId());

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName()).get(0);
        assertEquals(BASE_SHA, task.getBaseSha());

        // 分支 HEAD 就是基线本身（等价于「直接在 main 上回查」），
        // 且该 commit 自己「改了 6 个文件」——改前正是靠这个数字通过回查的。
        String branch = "feature/" + req.getCode();
        coordinator.registerBranch(task.getId(), branch, leader.getId(), leader.getName());
        gitLabApiClient.simulateMockCommit(projectRef(repo), BASE_SHA, branch,
                "张开发", "baseline-atbase@abc-bank.com", "张开发", "baseline-atbase@abc-bank.com",
                "init", List.of("a/A.java", "b/B.java", "c/C.java", "d/D.java", "e/E.java", "f/F.java"));
        gitLabApiClient.simulateMockCompare(projectRef(repo), BASE_SHA, BASE_SHA, List.of());

        CodeGenTask failed = coordinator.confirmLocal(task.getId(), branch, leader.getId(), leader.getName());

        assertEquals(CodeGenStatus.BLOCKED_VERIFY_FAILED, failed.getStatus(),
                "分支就是基线：没有任何交付，不许放行（改前这里会通过）");
        String reason = codeGenTaskRepository.findById(task.getId()).orElseThrow().getVerifyReason();
        assertTrue(reason.contains("没有差异"), "要说清与基线没有差异：" + reason);
        assertTrue(reason.contains("main"), "要写出基线 ref：" + reason);
    }

    @Test
    void branchWithDeliveryRelativeToBasePasses() {
        User leader = leader("baseline-pass@abc-bank.com");
        Repo repo = repo("baseline-pass", leader);
        gitLabApiClient.simulateMockBranch(projectRef(repo), "main", BASE_SHA);
        Requirement req = requirement("pass");
        link(req.getId(), repo.getId());

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName()).get(0);

        String branch = "feature/" + req.getCode();
        coordinator.registerBranch(task.getId(), branch, leader.getId(), leader.getName());
        gitLabApiClient.simulateMockCommit(projectRef(repo), FEATURE_SHA, branch,
                "张开发", "baseline-pass@abc-bank.com", "张开发", "baseline-pass@abc-bank.com",
                "feat: ok", List.of("a/A.java", "b/B.java"));
        gitLabApiClient.simulateMockCompare(projectRef(repo), BASE_SHA, FEATURE_SHA,
                List.of("a/A.java", "b/B.java"));

        CodeGenTask verified = coordinator.confirmLocal(task.getId(), branch, leader.getId(), leader.getName());

        assertEquals(CodeGenStatus.VERIFIED, verified.getStatus(), "相对基线有交付 → 通过");
        String reason = codeGenTaskRepository.findById(task.getId()).orElseThrow().getVerifyReason();
        assertTrue(reason.contains("相对基线"), "通过时也要说清口径：" + reason);
        assertTrue(reason.contains(BASE_SHA.substring(0, 7)), "要写 short sha：" + reason);
        assertTrue(reason.contains("2"), "要写文件数：" + reason);
        assertFalse(reason.contains("未记录基线"), "这次是真的比较过基线：" + reason);
    }
}
