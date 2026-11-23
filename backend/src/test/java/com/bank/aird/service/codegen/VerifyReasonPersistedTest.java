package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.CodeGenMode;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回查结论（{@code verify_reason} / {@code verify_at}，V36）必须<b>落库</b>。
 *
 * <p><b>本类守的是什么</b>：回查失败后任务行只显示「回查失败阻断」，而「实际 vs 应为」这种
 * 真正能指导修改的信息只活在那次 {@code POST .../verify} 的响应体里——关掉页面就没了。
 * 开发看到「阻断」却不知道该改什么，只能再点一次回查（这会再写一条 verify record）。
 * 所以判据必须落在<b>任务行上的持久化字段</b>：不是「接口这次返回了什么」，而是「下次打开还在不在」。</p>
 *
 * <p><b>为什么给全局 token</b>：分支不存在这条结论只在「有可用凭据」时才下
 * （{@code GitLabSyncService.verifyBranchAndCommit} 里：无凭据 + 分支读不到 → 「无法读取该仓库」，
 * <b>不会</b>说「分支不存在」——匿名读私有库必然 404，那是误诊）。所以这里给一个全局 token，
 * 让回查真的能下「分支不存在」的结论，否则这条判据测的会是另一条分支。</p>
 */
@SpringBootTest
@Transactional
@TestPropertySource(properties = "app.gitlab.token=verify-reason-test-token")
class VerifyReasonPersistedTest {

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
        dev.setGitAccountRef("verify-reason-git");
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
        r.setCode("REQ-VREASON-" + r.getId());
        r.setTitle("回查结论落库需求");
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

    private CodeGenTask reload(Long taskId) {
        return codeGenTaskRepository.findById(taskId)
                .orElseThrow(() -> new AssertionError("任务不见了：" + taskId));
    }

    // ---------- 判据 1：分支不存在 ----------

    @Test
    void branchMissingRecordsReasonWithBranchName() {
        User leader = leader("vreason-leader@abc-bank.com");
        Repo repo = repo("vreason-missing", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName()).get(0);
        String branch = "feature/" + req.getCode();
        coordinator.registerBranch(task.getId(), branch, leader.getId(), leader.getName());
        // 故意不模拟分支 → 回查得到「分支不存在」

        CodeGenTask failed = coordinator.confirmLocal(task.getId(), branch, leader.getId(), leader.getName());

        assertEquals(CodeGenStatus.BLOCKED_VERIFY_FAILED, failed.getStatus());
        CodeGenTask saved = reload(task.getId());
        assertNotNull(saved.getVerifyAt(), "结论时间必须落库（否则界面上只有一句没有时间的断言）");
        String reason = saved.getVerifyReason();
        assertNotNull(reason, "回查失败必须留下结论，否则界面只能说「回查失败」");
        assertTrue(reason.contains("分支不存在"), "结论要说明是分支不存在：" + reason);
        assertTrue(reason.contains(branch), "结论要带分支名，否则用户不知道该核哪一条：" + reason);
    }

    // ---------- 判据 2：身份不一致（本单的核心价值：两个邮箱都要在） ----------

    @Test
    void identityMismatchRecordsBothActualAndExpectedEmails() {
        User leader = leader("vreason-expected@abc-bank.com");
        Repo repo = repo("vreason-mismatch", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName()).get(0);
        String branch = "feature/" + req.getCode();
        coordinator.registerBranch(task.getId(), branch, leader.getId(), leader.getName());
        gitLabApiClient.simulateMockCommit(projectRef(repo), "sha-vreason-mismatch", branch,
                "李冒名", "someone-else@evil.example", "李冒名", "someone-else@evil.example",
                "feat: fake", List.of("a/A.java"));
        gitLabApiClient.simulateMockBranch(projectRef(repo), branch, "sha-vreason-mismatch");

        CodeGenTask failed = coordinator.confirmLocal(task.getId(), branch, leader.getId(), leader.getName());
        assertEquals(CodeGenStatus.BLOCKED_VERIFY_FAILED, failed.getStatus());

        String reason = reload(task.getId()).getVerifyReason();
        assertNotNull(reason);
        assertTrue(reason.contains("实际"), "要有「实际」一侧：" + reason);
        assertTrue(reason.contains("应为"), "要有「应为」一侧：" + reason);
        assertTrue(reason.contains("someone-else@evil.example"),
                "要写出实际提交人邮箱（这是开发改配置的唯一依据）：" + reason);
        assertTrue(reason.contains("vreason-expected@abc-bank.com"),
                "要写出应为的邮箱（登记牵头人）：" + reason);
    }

    // ---------- 判据 3：通过时也留痕 ----------

    @Test
    void passAlsoRecordsReasonWithFileCount() {
        User leader = leader("vreason-pass@abc-bank.com");
        Repo repo = repo("vreason-pass", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        CodeGenTask task = coordinator.start(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName()).get(0);
        String branch = "feature/" + req.getCode();
        coordinator.registerBranch(task.getId(), branch, leader.getId(), leader.getName());
        gitLabApiClient.simulateMockCommit(projectRef(repo), "sha-vreason-pass", branch,
                "张开发", "vreason-pass@abc-bank.com", "张开发", "vreason-pass@abc-bank.com",
                "feat: ok", List.of("a/A.java", "b/B.java"));
        gitLabApiClient.simulateMockBranch(projectRef(repo), branch, "sha-vreason-pass");

        CodeGenTask verified = coordinator.confirmLocal(task.getId(), branch, leader.getId(), leader.getName());

        assertEquals(CodeGenStatus.VERIFIED, verified.getStatus(), "author 一致且分支存在 → 通过");
        CodeGenTask saved = reload(task.getId());
        String reason = saved.getVerifyReason();
        assertNotNull(reason, "通过时也要留痕——否则「为什么这次通过了」以后无从回答");
        assertTrue(reason.contains("变更文件数"), "通过时的结论要带变更文件数：" + reason);
        assertTrue(reason.contains("2"), "本用例模拟了 2 个文件：" + reason);
        assertNotNull(saved.getVerifyAt());
    }

    // ---------- 判据 4：没查成 ≠ 查了不通过 ----------

    /**
     * 上游抛异常（这里用「仓库不存在」触发 {@code verifyBranchAndCommit} 内部抛错，与上游 5xx 走
     * 同一条 catch 分支：都是 RuntimeException、都不产生结论）→ <b>状态与 reason 都不动</b>。
     *
     * <p>方法级 {@code NOT_SUPPORTED}：这个用例要让异常真的穿过事务边界（在 {@code @Transactional}
     * 测试里，内层事务被标记 rollback-only 会让后续断言读到一半的状态，反而测不清）。</p>
     */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void exceptionKeepsPreviousReasonAndStatus() {
        Long requirementId = requirementRepository.findAll().stream()
                .findFirst()
                .orElseThrow(() -> new AssertionError("种子数据里没有需求，无法构造任务")).getId();

        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(requirementId);
        task.setMode(CodeGenMode.LOCAL);
        task.setStatus(CodeGenStatus.VERIFYING);
        task.setRepoId(999_999_999L); // 不存在的仓库 → 回查内部抛 404，没取得任何结论
        task.setBranchName("feature/prev-reason");
        task.setVerifyReason("上一次的结论：提交作者与登记牵头人不一致（实际：a@x.com，应为：b@abc-bank.com）");
        task.setVerifyAt(Instant.parse("2026-11-01T00:00:00Z"));
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        Long taskId = codeGenTaskRepository.save(task).getId();

        try {
            Long operatorId = userRepository.findByUsername("dev").orElseThrow().getId();
            assertThrows(BusinessException.class, () -> coordinator.verify(taskId, operatorId, "张开发"),
                    "仓库不存在 → 回查内部抛错，异常必须原样上抛（不许被吞成「回查失败」）");

            CodeGenTask after = reload(taskId);
            assertEquals("上一次的结论：提交作者与登记牵头人不一致（实际：a@x.com，应为：b@abc-bank.com）",
                    after.getVerifyReason(), "没查成不许覆盖上一次的结论（那会让人去改一条没问题的分支）");
            assertEquals(Instant.parse("2026-11-01T00:00:00Z"), after.getVerifyAt(),
                    "结论时间也不许动");
            assertEquals(CodeGenStatus.VERIFYING, after.getStatus(), "任务状态不因「没查成」而改变");
        } finally {
            codeGenTaskRepository.deleteById(taskId);
        }
    }

    // ---------- 判据 5：超长结论不许把保存打挂 ----------

    @Test
    void overlongReasonIsTruncatedInsteadOfFailingTheSave() {
        Long requirementId = requirementRepository.findAll().stream()
                .findFirst()
                .orElseThrow(() -> new AssertionError("种子数据里没有需求，无法构造任务")).getId();

        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(requirementId);
        task.setMode(CodeGenMode.LOCAL);
        task.setStatus(CodeGenStatus.BLOCKED_VERIFY_FAILED);
        task.setRepoId(1L);
        task.setBranchName("feature/long-reason");
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());

        // 构造一条 1500 字符的结论（真实链路里很难造，但列宽风险是真的：V36 列宽 1000）
        String huge = "分支不存在：" + "very-long-branch-name/".repeat(80);
        assertTrue(huge.length() > LocalAgentGenCoordinator.VERIFY_REASON_MAX,
                "元断言：这条结论必须真的超过列宽，否则测不到截断");

        coordinator.recordVerifyConclusion(task, huge, Instant.now());
        CodeGenTask saved = codeGenTaskRepository.saveAndFlush(task); // 不抛 500 才算过

        assertEquals(LocalAgentGenCoordinator.VERIFY_REASON_MAX, saved.getVerifyReason().length(),
                "必须正好截到列宽（不是「碰巧没超」）");
        assertTrue(saved.getVerifyReason().endsWith("…"), "截断要留可见标记：" + saved.getVerifyReason()
                .substring(Math.max(0, saved.getVerifyReason().length() - 20)));
        assertTrue(huge.startsWith(saved.getVerifyReason().substring(0, 50)), "截断只砍尾巴，不改开头");
        assertNotNull(saved.getVerifyAt());
    }

    @Test
    void truncationHelperLeavesShortReasonUntouched() {
        assertEquals("分支不存在：feature/x",
                LocalAgentGenCoordinator.truncateVerifyReason("  分支不存在：feature/x  ", 1000),
                "短结论只去首尾空白，一个字都不许改");
        assertNull(LocalAgentGenCoordinator.truncateVerifyReason(null, 1000), "null 入参保持 null");
        String exactly = "x".repeat(1000);
        assertEquals(1000, LocalAgentGenCoordinator.truncateVerifyReason(exactly, 1000).length(),
                "恰好等于列宽时不截断、也不补省略号");
        assertTrue(LocalAgentGenCoordinator.truncateVerifyReason(exactly + "y", 1000).endsWith("…"),
                "超出 1 个字符也要截断并标注");
    }
}
