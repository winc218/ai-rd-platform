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
import com.bank.aird.infra.CommitPublisher;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.identity.GitCredentialService;
import com.bank.aird.service.identity.PushCredential;
import com.bank.aird.service.identity.CommitIdentity;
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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

/**
 * 第二层防线：<b>提交结果 sha 为空时，任务绝不能进 PUSHED</b>。
 *
 * <p><b>为什么要两层</b>：第一层（{@code GitLabApiClient.call()} 非 2xx 抛错）挡住「上游明确拒绝」；
 * 但还有一类形态它挡不住——上游返回 <b>2xx</b> 却没有 commit id（响应体异常、代理改写、GitLab 某些
 * 版本的怪异响应）。此时 {@code call()} 不会抛，{@code CommitResult.sha()} 仍是 null，
 * 若协调器照着往下走，用户又会看到「已推送分支」而仓库里什么都没有。</p>
 *
 * <p><b>为什么用 {@code @SpyBean} 打桩 {@code GitLabSyncService} 而不是 {@code @MockBean}</b>：
 * 只需要替换「提交这一步的返回」，其余建分支/建 MR/身份解析都要走真实实现——若整体 mock，
 * 测出来的就不是协调器的真实行为了。</p>
 */
// 路径A 声明：本类断言的是「平台建分支/提交/建 MR」，能力保留、默认已关（见 PlatformPush）。
@TestPropertySource(properties = PlatformPush.ENABLED)
@SpringBootTest
class PlatformGenCommitGuardTest {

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
        r.setCode("REQ-GUARD-" + r.getId());
        r.setTitle("提交守卫需求");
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

    /**
     * 上游「成功」但不给 sha（2xx 无 id / 代理改写响应 / 空响应体）——
     * 协调器必须把它当失败，不得把任务推进到 PUSHED。
     *
     * <p><b>为什么断言「有审计留痕」而不是「任务行还在」</b>：{@code run()} 上的
     * {@code @Transactional} 会随抛错整体回滚，任务行也一并消失；因此失败必须留下**独立事务**的
     * 审计（与既有的 {@code CODEGEN_IDENTITY_BLOCKED} 同一套路），否则用户只看得到一个 500，
     * 不知道是「提交被拒」还是「网络抖动」。</p>
     */
    @Test
    void commitWithoutShaMustNotMarkTaskAsPushed() {
        User leader = leader();
        Repo repo = repo("guard", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        gitCredentialService.bind(leader.getId(), repo.getId(), GitCredentialType.PAT, "glpat-guard-abc", null, null);

        // 只替换「带身份凭据的提交」这一个重载：返回 sha=null、fileCount=1 的「成功」结果
        doReturn(new CommitPublisher.CommitResult(null, null, 1))
                .when(gitLabSyncService).commitFiles(
                        any(), anyString(), anyList(), anyString(),
                        any(CommitIdentity.class), any(PushCredential.class));

        User dev = userRepository.findByUsername("dev").orElseThrow();

        assertThrows(BusinessException.class,
                () -> coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName()),
                "提交结果没有 sha 时必须抛错，不能静默当作成功");

        // 无论如何不得出现 PUSHED / MR_CREATED / REVIEWING
        assertTrue(codeGenTaskRepository.findByRequirementId(req.getId()).stream()
                        .noneMatch(t -> t.getStatus() == CodeGenStatus.PUSHED),
                "sha 为空却标记 PUSHED，等于告诉用户「已推送」，而仓库里什么都没有");
        // 不得继续建 MR
        assertTrue(gitLabApiClient.callLog().stream().noneMatch(c -> c.startsWith("createMergeRequest")),
                "提交没成功就不该继续建 MR");
        // 独立事务留痕：回滚也要看得见
        assertTrue(auditLogRepository.findAll().stream()
                        .anyMatch(a -> "CODEGEN_COMMIT_UNVERIFIED".equals(a.getAction())
                                && req.getId().equals(a.getRequirementId())),
                "提交结果不可信时必须留审计痕迹，不能只剩一个 500");
    }

    /**
     * 反向守卫：sha 正常时全链路必须照常走完 —— 防止上面那条断言被改成「永远失败」也算通过。
     */
    @Test
    void commitWithShaStillReachesReviewing() {
        User leader = leader();
        Repo repo = repo("guard-ok", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        gitCredentialService.bind(leader.getId(), repo.getId(), GitCredentialType.PAT, "glpat-guard-ok", null, null);

        User dev = userRepository.findByUsername("dev").orElseThrow();

        List<CodeGenTask> tasks = coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName());
        assertEquals(1, tasks.size());
        assertEquals(CodeGenStatus.REVIEWING, tasks.get(0).getStatus(), "正常路径不应被守卫误伤");
        assertNotNull(tasks.get(0).getCommitSha());
    }

    /**
     * 上游明确拒绝（第一层防线抛错）时，绝不能留下「已推送」的痕迹。
     *
     * <p>注意这里不断言「任务行必须还在」：当前 {@code run()} 上的 {@code @Transactional}
     * 会让整个调用回滚，连任务行一起消失——这正是第三件事（把外部 HTTP 移出事务）要解决的
     * 问题，本用例只管「不能出现 PUSHED」。</p>
     */
    @Test
    void commitRejectedByUpstreamAlsoLeavesNoPushedTrace() {
        User leader = leader();
        Repo repo = repo("guard-reject", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        gitCredentialService.bind(leader.getId(), repo.getId(), GitCredentialType.PAT, "glpat-guard-rej", null, null);

        doThrow(new BusinessException(400, "GitLab 调用失败：POST /repository/commits → 上游返回 400"))
                .when(gitLabSyncService).commitFiles(
                        any(), anyString(), anyList(), anyString(),
                        any(CommitIdentity.class), any(PushCredential.class));

        User dev = userRepository.findByUsername("dev").orElseThrow();
        assertThrows(BusinessException.class,
                () -> coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName()));

        assertTrue(codeGenTaskRepository.findByRequirementId(req.getId()).stream()
                        .noneMatch(t -> t.getStatus() == CodeGenStatus.PUSHED),
                "上游拒绝提交后不得出现任何 PUSHED 任务");
    }
}
