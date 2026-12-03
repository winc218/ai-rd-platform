package com.bank.aird.service.codegen;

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
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodegenPublishOutboxRepository;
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
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

/**
 * 事务边界：<b>打外网的那一刻不能持有数据库事务</b>，而且 outbox 的 SENDING
 * 必须在打网络之前<b>已经提交进库</b>。
 *
 * <p>这两条是整个 outbox 存在的理由。第一条不难理解：事务罩着 HTTP 时，网络往返期间
 * 一直占着连接与行锁。第二条更关键——{@code SENDING} 如果还挂在未提交的事务里，
 * 进程在 HTTP 中途崩掉时它随之消失，恢复任务根本不知道「有过这次尝试」，
 * 于是 outbox 变成装饰品。</p>
 */
// 路径A 声明：本类断言的是「平台建分支/提交/建 MR」，能力保留、默认已关（见 PlatformPush）。
@TestPropertySource(properties = PlatformPush.ENABLED)
@SpringBootTest
class PublishOutboxTransactionBoundaryTest {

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
    private CodegenPublishOutboxRepository outboxRepository;
    @Autowired
    private GitCredentialService gitCredentialService;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private IdGenerator idGenerator;

    /** 提交发生时是否持有事务（由打桩在外部调用那一刻采样）。 */
    private final AtomicBoolean txActiveDuringCommit = new AtomicBoolean(true);
    /** 提交发生时，另一个线程能否看到 SENDING 行（即事务是否已提交）。 */
    private final List<String> sendingStatesSeenFromOutside = new ArrayList<>();

    @BeforeEach
    void reset() {
        gitLabApiClient.resetMock();
        txActiveDuringCommit.set(true);
        sendingStatesSeenFromOutside.clear();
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
        r.setCode("REQ-OUTBOX-" + r.getId());
        r.setTitle("事务边界需求");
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
     * 在 {@code commitFiles} 被调用的**那一刻**采样：事务是否活跃、SENDING 是否已对别的线程可见。
     *
     * <p>用 {@code doAnswer} 包住真实调用而<b>不是</b>替换整个返回：既采样现场，又让流程真的走完。</p>
     */
    private void spyCommitMoment() {
        doAnswer(invocation -> {
            txActiveDuringCommit.set(TransactionSynchronizationManager.isActualTransactionActive());
            // 另一个线程读：能看到 SENDING 才说明事务 2 真的提交了
            Thread probe = new Thread(() -> outboxRepository
                    .findAll().stream()
                    .filter(o -> o.getState() != null
                            && "SENDING".equals(o.getState().name()))
                    .findFirst()
                    .ifPresent(o -> sendingStatesSeenFromOutside.add(o.getState().name())));
            probe.start();
            probe.join(5000);
            return invocation.callRealMethod();
        }).when(gitLabSyncService).commitFiles(
                any(), anyString(), anyList(), anyString(),
                any(CommitIdentity.class), any(PushCredential.class));
    }

    @Test
    void 打仓库接口时不得持有数据库事务() {
        User leader = leader();
        Repo repo = repo("txb", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        gitCredentialService.bind(leader.getId(), repo.getId(), GitCredentialType.PAT, "glpat-txb-abc", null, null);
        spyCommitMoment();

        User dev = userRepository.findByUsername("dev").orElseThrow();
        coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName());

        assertFalse(txActiveDuringCommit.get(),
                "commitFiles 期间仍持有事务：网络往返整个占着连接和行锁，"
                        + "上游慢一点就把连接池拖干——这正是要把外部调用挪出事务的原因");
    }

    @Test
    void 打仓库接口时SENDING已提交进库() {
        User leader = leader();
        Repo repo = repo("txc", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        gitCredentialService.bind(leader.getId(), repo.getId(), GitCredentialType.PAT, "glpat-txc-abc", null, null);
        spyCommitMoment();

        User dev = userRepository.findByUsername("dev").orElseThrow();
        coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName());

        assertTrue(sendingStatesSeenFromOutside.contains("SENDING"),
                "发 HTTP 时别的线程看不到 SENDING：说明事务 2 还没提交就打了网络。"
                        + "进程此刻崩掉，库里什么都不剩，恢复任务无从知道「有过这次尝试」——"
                        + "outbox 就成了装饰品");
    }

    @Test
    void 提交成功后outbox落在COMMITTED且带sha() {
        User leader = leader();
        Repo repo = repo("txd", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        gitCredentialService.bind(leader.getId(), repo.getId(), GitCredentialType.PAT, "glpat-txd-abc", null, null);

        User dev = userRepository.findByUsername("dev").orElseThrow();
        coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName());

        CodeGenTask task = codeGenTaskRepository.findByRequirementId(req.getId()).stream()
                .filter(t -> t.getStatus() == CodeGenStatus.REVIEWING)
                .findFirst().orElseThrow(() -> new AssertionError("正常链路应推进到 REVIEWING"));

        var outbox = outboxRepository.findFirstByCodeGenTaskIdOrderByCreatedAtDesc(task.getId()).orElseThrow();
        assertEquals("COMMITTED", outbox.getState().name());
        assertEquals(task.getCommitSha(), outbox.getCommitSha(),
                "outbox 里的 sha 必须与任务行一致，否则恢复任务对账时两边说的不是同一件事");
        assertEquals("MR_CREATED", outbox.getStep().name(), "建完 MR 后 step 应推到终点");
    }

    @Test
    void 提交失败时outbox不留在SENDING() {
        User leader = leader();
        Repo repo = repo("txe", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        gitCredentialService.bind(leader.getId(), repo.getId(), GitCredentialType.PAT, "glpat-txe-abc", null, null);

        doReturn(new CommitPublisher.CommitResult(null, null, 1))
                .when(gitLabSyncService).commitFiles(
                        any(), anyString(), anyList(), anyString(),
                        any(CommitIdentity.class), any(PushCredential.class));

        User dev = userRepository.findByUsername("dev").orElseThrow();
        try {
            coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName());
        } catch (RuntimeException expected) {
            // 这条路径本来就该抛（sha 为空不得当成功）
        }

        var rows = outboxRepository.findAll().stream()
                .filter(o -> req.getId().equals(o.getRequirementId()))
                .toList();
        assertFalse(rows.isEmpty(), "失败也必须留下 outbox 行，否则「这次到底做了什么」无从查起");
        assertTrue(rows.stream().noneMatch(o -> "SENDING".equals(o.getState().name())),
                "请求已经返回了，就不该再留 SENDING：恢复任务会把「已知结果」重新当成「还在路上」去查");
        // 【为什么这里必须是 UNKNOWN 而不是 FAILED_TERMINAL】
        // 上游回了 2xx 却没给 commit id——请求发出去了、也回来了，但返回里没有任何东西能证明
        // 代码进了仓库。这不是「已经知道失败」，而是「还不知道」。写成终态等于关掉唯一能查清它
        // 的路径：终态不可认领，用户点「核对提交」也查不了，代码可能就在仓库里而平台永远不说。
        // 恢复任务会按内容哈希去分支上核对：一致就认领，一个文件都没有才落成「确认没落地」。
        assertTrue(rows.stream().anyMatch(o -> "UNKNOWN".equals(o.getState().name())),
                "「2xx 但没有 sha」是结果未知，不是失败。实际："
                        + rows.stream().map(o -> o.getState().name()).toList());
        assertTrue(rows.stream().noneMatch(o -> "COMMITTED".equals(o.getState().name())),
                "没有 commit id 绝不能落成成功态——那等于替上游担保它没担保的事");
    }
}
