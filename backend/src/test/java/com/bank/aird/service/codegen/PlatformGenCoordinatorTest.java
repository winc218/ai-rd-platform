package com.bank.aird.service.codegen;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.CodeGenMode;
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
import com.bank.aird.service.identity.GitCredentialService;
import com.bank.aird.service.identity.IdentityUnresolvedException;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模式A 全链路（Mock GitLab）：加锁 → 工作区 → 上下文 → 生成 → 冲突预检 → 建分支 → 提交 → 建 MR → MR_CREATED → REVIEWING（T05 收尾）。
 *
 * <p>P0 修复：未绑定个人凭据 → <b>fail-closed 阻断</b>（不建 MR / 不产生提交），绝不回退服务账号代 push（60-3）。</p>
 */
// 路径A 声明：本类断言的是「平台建分支/提交/建 MR」，能力保留、默认已关（见 PlatformPush）。
@TestPropertySource(properties = PlatformPush.ENABLED)
@SpringBootTest
@Transactional
class PlatformGenCoordinatorTest {

    @Autowired
    private PlatformGenCoordinator coordinator;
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

    @org.junit.jupiter.api.BeforeEach
    void resetMockState() {
        gitLabApiClient.resetMock();
    }

    private Repo repo(String key, User owner) {
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, owner == null ? null : owner.getId()));
    }

    /** 补齐牵头人 Git 身份（T10：模式A 提交前须解析并强校验该仓库牵头人身份）。 */
    private User leader() {
        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail("platform-leader@abc-bank.com");
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("platform-leader-git");
        return userRepository.save(dev);
    }

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-PLAT-" + r.getId());
        r.setTitle("平台自动生成需求");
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

    @Test
    void platformFullChainReachesReviewing() {
        User leader = leader();
        Repo repo = repo("plat", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        // P0 修复：默认路径A 须绑定个人凭据（否则 fail-closed 阻断）
        gitCredentialService.bind(leader.getId(), repo.getId(), GitCredentialType.PAT, "glpat-plat-abc123", null, null);

        User dev = userRepository.findByUsername("dev").orElseThrow();

        List<CodeGenTask> tasks = coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName());
        assertEquals(1, tasks.size());
        CodeGenTask task = tasks.get(0);
        assertEquals(CodeGenMode.PLATFORM, task.getMode());
        // T05 收尾：模式A 终态由 MR_CREATED 推进至 REVIEWING（进入⑥代码评审，等待牵头人 approve 认领）
        assertEquals(CodeGenStatus.REVIEWING, task.getStatus(), "模式A 全链路应收尾至 REVIEWING");
        assertNotNull(task.getMrIid());
        assertNotNull(task.getMrUrl());
        assertNotNull(task.getCommitSha());
        assertNotNull(task.getConflictReportJson());
        assertEquals("feature/" + req.getCode(), task.getBranchName());
        assertNotNull(task.getLockKey());
        assertNotNull(task.getWorkspacePath());
        // T10：写提交身份快照（author/committer=牵头人；路径A 非平台注入）
        assertNotNull(task.getIdentitySnapshotId(), "T10：模式A 提交后应写 CommitIdentitySnapshot");

        // 与状态机衔接：需求进入 ⑤ 代码生成评审中（T05 边界：不得自动推进到 ⑦ UNIT_TEST_VERIFYING）
        assertEquals(RequirementStatus.CODE_GEN_REVIEWING,
                requirementRepository.findById(req.getId()).orElseThrow().getStatus());
    }

    @Test
    void unboundCredentialBlocksTaskWithoutCommitOrMr() {
        User leader = leader();
        Repo repo = repo("plat-block", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        // 未绑定个人凭据 → 默认路径A 无凭据、未获批 → 必须阻断（不代 push）
        User dev = userRepository.findByUsername("dev").orElseThrow();

        assertThrows(IdentityUnresolvedException.class,
                () -> coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName()),
                "未绑定凭据 → fail-closed 阻断");

        // 阻断：不产生提交 / 不建 MR（任务即便存在也均无 commitSha / mrIid），且未调用提交/MR API
        assertTrue(codeGenTaskRepository.findByRequirementId(req.getId()).stream()
                        .allMatch(t -> t.getCommitSha() == null && t.getMrIid() == null),
                "阻断时不得产生提交（无 commit / 无 MR）");
        assertTrue(gitLabApiClient.callLog().stream().noneMatch(c -> c.startsWith("commitFiles")),
                "阻断时不得调用 Commits API 提交");
        assertTrue(gitLabApiClient.callLog().stream().noneMatch(c -> c.startsWith("createMergeRequest")),
                "阻断时不得建 MR");
        // 阻断留痕（REQUIRES_NEW 审计，独立事务提交，不随回滚丢失）
        assertTrue(auditLogRepository.findAll().stream()
                        .anyMatch(a -> "CODEGEN_IDENTITY_BLOCKED".equals(a.getAction())
                                && req.getId().equals(a.getRequirementId())),
                "阻断应写审计留痕 CODEGEN_IDENTITY_BLOCKED");
    }
}
