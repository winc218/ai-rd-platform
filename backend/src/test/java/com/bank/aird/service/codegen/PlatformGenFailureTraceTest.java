package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.identity.CommitIdentity;
import com.bank.aird.service.identity.GitCredentialService;
import com.bank.aird.service.identity.PushCredential;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.bank.aird.support.PlatformPush;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.boot.test.mock.mockito.SpyBean;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;

/**
 * 失败必须留下痕迹：<b>外部调用搬出事务后，任务行不能随着异常一起消失</b>。
 *
 * <p><b>要钉死的缺陷</b>：{@code PlatformGenCoordinator.run()} 原先带 {@code @Transactional}，
 * 而它内部有四次外部 HTTP（建分支、提交、回查提交作者、建 MR）。任何一步失败都会让整个方法回滚，
 * 于是<b>连任务行也一起消失</b>：用户点「生成代码」只收到一个 500，回到页面上看不到任何任务，
 * 既不知道哪个仓库失败了、也不知道失败在哪一步，只能重试——而重试可能重复提交。</p>
 *
 * <p><b>这条测试管什么</b>：失败后任务行仍在、状态是 {@link CodeGenStatus#FAILED}、
 * 没有半截的 commit / MR 字段，并且有独立事务的审计留痕。事务边界本身由实现保证，
 * 这里从「用户能不能看见」这个外部行为来验。</p>
 *
 * <p><b>为什么留痕要 REQUIRES_NEW</b>：调用方 {@code CrossRepoCoordinator.submitCrossRepo}
 * 仍可能带着事务（它会连带做依赖联动、MR 互带、放行门槛校验）。只有独立事务写下的状态与审计，
 * 才不会被调用方后续的失败一起回滚掉。</p>
 */
// 路径A 声明：本类断言的是「平台建分支/提交/建 MR」，能力保留、默认已关（见 PlatformPush）。
@TestPropertySource(properties = PlatformPush.ENABLED)
@SpringBootTest
class PlatformGenFailureTraceTest {

    @Autowired
    private PlatformGenCoordinator coordinator;
    @SpyBean
    private GitLabSyncService gitLabSyncService;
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
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private GitCredentialService gitCredentialService;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private IdGenerator idGenerator;

    @BeforeEach
    void resetMockState() {
        gitLabApiClient.resetMock();
    }

    private User leader() {
        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail("platform-leader@abc-bank.com");
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("platform-leader-git");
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
        r.setCode("REQ-TRACE-" + r.getId());
        r.setTitle("失败留痕需求");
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

    /** 上游拒绝提交 → 任务行必须留下来并被标成「失败」。 */
    @Test
    void commitFailureKeepsTaskRowWithFailedStatus() {
        User leader = leader();
        Repo repo = repo("trace", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        gitCredentialService.bind(leader.getId(), repo.getId(), GitCredentialType.PAT, "glpat-trace-abc", null, null);

        doThrow(new BusinessException(400, "GitLab 调用失败：POST /repository/commits → 上游返回 400"))
                .when(gitLabSyncService).commitFiles(
                        any(), anyString(), anyList(), anyString(),
                        any(CommitIdentity.class), any(PushCredential.class));

        User dev = userRepository.findByUsername("dev").orElseThrow();
        assertThrows(BusinessException.class,
                () -> coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName()));

        List<CodeGenTask> tasks = codeGenTaskRepository.findByRequirementId(req.getId());
        assertEquals(1, tasks.size(),
                "失败后任务行必须还在：否则用户回到页面什么都看不到，只知道「出错了」");
        CodeGenTask task = tasks.get(0);
        assertEquals(CodeGenStatus.FAILED, task.getStatus(),
                "失败必须落到「失败」这个可见状态，而不是停在生成中或已被删除");
        assertNull(task.getCommitSha(), "失败的任务不该留下 commit sha");
        assertNull(task.getMrIid(), "失败的任务不该留下 MR");
    }

    /** 失败的同时必须写下可查的原因，否则「失败」只是一个没有信息量的词。 */
    @Test
    void commitFailureWritesAuditTraceWithReason() {
        User leader = leader();
        Repo repo = repo("trace-audit", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        gitCredentialService.bind(leader.getId(), repo.getId(), GitCredentialType.PAT, "glpat-trace-audit", null, null);

        doThrow(new BusinessException(400, "GitLab 调用失败：POST /repository/commits → 上游返回 400"))
                .when(gitLabSyncService).commitFiles(
                        any(), anyString(), anyList(), anyString(),
                        any(CommitIdentity.class), any(PushCredential.class));

        User dev = userRepository.findByUsername("dev").orElseThrow();
        assertThrows(BusinessException.class,
                () -> coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName()));

        assertTrue(auditLogRepository.findAll().stream()
                        .anyMatch(a -> "CODEGEN_TASK_FAILED".equals(a.getAction())
                                && req.getId().equals(a.getRequirementId())),
                "失败必须留审计（CODEGEN_TASK_FAILED），否则排查时只剩一个 500");
    }

    /** 提交都没成功，绝不能继续去建 MR。 */
    @Test
    void commitFailureDoesNotCreateMergeRequest() {
        User leader = leader();
        Repo repo = repo("trace-nomr", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        gitCredentialService.bind(leader.getId(), repo.getId(), GitCredentialType.PAT, "glpat-trace-nomr", null, null);

        doThrow(new BusinessException(400, "GitLab 调用失败：POST /repository/commits → 上游返回 400"))
                .when(gitLabSyncService).commitFiles(
                        any(), anyString(), anyList(), anyString(),
                        any(CommitIdentity.class), any(PushCredential.class));

        User dev = userRepository.findByUsername("dev").orElseThrow();
        assertThrows(BusinessException.class,
                () -> coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName()));

        assertTrue(gitLabApiClient.callLog().stream().noneMatch(c -> c.startsWith("createMergeRequest")),
                "提交失败却继续建 MR，等于让用户看到一个指向空分支的 MR");
    }

    /** 提交身份阻断也是失败的一种，同样不能只剩一个异常。 */
    @Test
    void identityBlockedKeepsTaskRowWithFailedStatus() {
        User leader = leader();
        Repo repo = repo("trace-identity", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        // 不绑定个人凭据 → 路径A 阻断

        User dev = userRepository.findByUsername("dev").orElseThrow();
        assertThrows(BusinessException.class,
                () -> coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName()));

        List<CodeGenTask> tasks = codeGenTaskRepository.findByRequirementId(req.getId());
        assertEquals(1, tasks.size(), "身份阻断后任务行也必须还在，否则用户看不到是哪个仓库卡住了");
        assertEquals(CodeGenStatus.FAILED, tasks.get(0).getStatus());
    }

    /** 反向守卫：正常路径不能被这次的改动改坏（任务只有一条、终态 REVIEWING）。 */
    @Test
    void successPathStillLeavesSingleReviewingTask() {
        User leader = leader();
        Repo repo = repo("trace-ok", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        gitCredentialService.bind(leader.getId(), repo.getId(), GitCredentialType.PAT, "glpat-trace-ok", null, null);

        User dev = userRepository.findByUsername("dev").orElseThrow();
        List<CodeGenTask> tasks = coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName());

        assertEquals(1, tasks.size(), "正常路径仍应只产生一条任务");
        assertEquals(CodeGenStatus.REVIEWING, tasks.get(0).getStatus());
        assertNotNull(tasks.get(0).getCommitSha());
        assertEquals(1, codeGenTaskRepository.findByRequirementId(req.getId()).size(),
                "不能在正常路径上重复插入任务行");
    }
}
