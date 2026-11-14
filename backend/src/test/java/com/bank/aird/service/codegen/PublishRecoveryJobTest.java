package com.bank.aird.service.codegen;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodegenPublishOutbox;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.OutboxState;
import com.bank.aird.enums.OutboxStep;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.CommitPublisher;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodegenPublishOutboxRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 恢复任务：<b>先回查，后决定</b>。
 *
 * <p><b>为什么不能「超时就重投」</b>：提交是一次非幂等的外部调用。HTTP 超时只说明「我们没等到答复」，
 * 不说明「对方没做」。此时重投会造出<b>第二个 commit</b>——同一份改动在分支上出现两次，
 * 而且没有任何一条记录能说清这两次里哪次算数。所以恢复路径必须能凭<b>内容哈希</b>认出
 * 「分支上那个状态就是我要提交的那一次」，认得出来才认领；认不出来宁可交人工，
 * 也不能替用户再提交一次。</p>
 *
 * <p><b>三条出口</b>（缺一条就会把某种情况永久卡死）：</p>
 * <ol>
 *   <li>预期文件全部在分支上且内容哈希逐个对得上 → 认领为 COMMITTED，任务推进 PUSHED，
 *       <b>并且不调提交接口</b>；</li>
 *   <li>有文件的内容与预期不符 → FAILED_TERMINAL，不重投。此时「有人动过这些文件」，
 *       自动重投会把人的改动冲掉；</li>
 *   <li>预期文件在分支上一个都不存在 → 那次提交确实没落地，退回 FAILED_RETRYABLE。
 *       注意这里<b>仍不自动重投</b>：重投是「替用户决定再提交一次」，由人工触发的重试来做。</li>
 * </ol>
 */
@SpringBootTest
class PublishRecoveryJobTest {

    private static final long ID_BASE = 970000L;
    private static final long ID_SPAN = 9_000L;
    private static final String BRANCH = "feature/REQ-RECOVER";
    private static final AtomicLong SEQ = new AtomicLong();

    @Autowired
    private PublishRecoveryJob recoveryJob;
    @Autowired
    private PublishOutboxService outboxService;
    @Autowired
    private CodegenPublishOutboxRepository outboxRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private RepoService repoService;
    @Autowired
    private GitLabSyncService gitLabSyncService;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private IdGenerator idGenerator;

    private final List<Long> createdRepos = new ArrayList<>();

    @BeforeEach
    void setUp() {
        gitLabApiClient.resetMock();
        cleanup();
    }

    @AfterEach
    void tearDown() {
        cleanup();
    }

    private void cleanup() {
        outboxRepository.findAll().stream()
                .filter(o -> o.getRequirementId() != null && o.getRequirementId() >= ID_BASE
                        && o.getRequirementId() < ID_BASE + ID_SPAN)
                .forEach(outboxRepository::delete);
        codeGenTaskRepository.findAll().stream()
                .filter(t -> t.getRequirementId() != null && t.getRequirementId() >= ID_BASE
                        && t.getRequirementId() < ID_BASE + ID_SPAN)
                .forEach(codeGenTaskRepository::delete);
        requirementRepository.findAll().stream()
                .filter(r -> r.getId() != null && r.getId() >= ID_BASE && r.getId() < ID_BASE + ID_SPAN)
                .forEach(requirementRepository::delete);
        for (Long repoId : createdRepos) {
            repoRepository.findById(repoId).ifPresent(repoRepository::delete);
        }
        createdRepos.clear();
    }

    // ---------- 脚手架 ----------

    private record Fixture(Requirement requirement, Long repoId, CodeGenTask task,
                           CodegenPublishOutbox outbox) {
    }

    private record Expected(List<PublishOutboxService.OutboxFile> files, Map<String, String> contents) {
    }

    private Expected expected(String aContent, String bContent) {
        Map<String, String> contents = new LinkedHashMap<>();
        contents.put("src/main/java/A.java", aContent);
        contents.put("src/main/java/B.java", bContent);
        return new Expected(List.of(
                PublishOutboxService.OutboxFile.of("src/main/java/A.java", aContent, "create"),
                PublishOutboxService.OutboxFile.of("src/main/java/B.java", bContent, "create")),
                contents);
    }

    /**
     * 造一条「提交发出去了、结果未知」的现场。
     *
     * @param commitToBranch true = 分支上真有这批内容（模拟「其实提交成功了」）；
     *                       false = 只建了分支、内容没落地（模拟「提交确实没成功」）
     */
    private Fixture fixture(Expected expected, boolean commitToBranch) {
        long id = ID_BASE + SEQ.incrementAndGet();
        User owner = userRepository.findByUsername("dev").orElseThrow();

        Requirement req = new Requirement();
        req.setId(id);
        req.setCode("REQ-RECOVER-" + id);
        req.setTitle("恢复任务需求");
        req.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        req.setCreatedAt(Instant.now());
        req.setUpdatedAt(Instant.now());
        requirementRepository.save(req);

        String repoKey = "recover" + id;
        var repo = repoService.create(new RepoCreateRequest("恢复仓库" + id, repoKey,
                "http://gitlab.intra/x/recover.git", null, "main", "职责", "Java17",
                RepoType.BACKEND, "TOKEN", null, owner.getId()));
        createdRepos.add(repo.getId());

        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(req.getId());
        task.setRepoId(repo.getId());
        task.setBranchName(BRANCH);
        task.setStatus(CodeGenStatus.GENERATED);
        task.setXrepoGroupId("XREQ-" + req.getId());
        task.setConflictReportJson("{\"sameFile\":[],\"sameClass\":[],\"apiContract\":[],"
                + "\"total\":0,\"hasConflict\":false}");
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        codeGenTaskRepository.save(task);

        CodegenPublishOutbox outbox = outboxService.open(task.getId(), req.getId(), repo.getId(),
                BRANCH, "main", expected.files());
        outboxService.markSending(outbox.getId());

        gitLabSyncService.createBranch(repo.getId(), BRANCH, null);
        if (commitToBranch) {
            commit(repo.getId(), expected);
        }
        return new Fixture(req, repo.getId(), task, outboxService.requireById(outbox.getId()));
    }

    private void commit(Long repoId, Expected expected) {
        List<CommitPublisher.FileBlob> blobs = expected.contents().entrySet().stream()
                .map(e -> new CommitPublisher.FileBlob("create", e.getKey(), e.getValue()))
                .toList();
        gitLabSyncService.commitFiles(repoId, BRANCH, blobs, "[REQ-RECOVER] 恢复任务",
                new CommitPublisher.GitAuthor("张开发", "platform-leader@abc-bank.com"));
    }

    /** 把这条 outbox 的 updatedAt 推到很久以前，让它落进「超时」窗口。 */
    private void makeStale(CodegenPublishOutbox outbox) {
        outbox.setUpdatedAt(Instant.now().minusSeconds(7200));
        outboxRepository.save(outbox);
    }

    private String branchHead(Long repoId) {
        return gitLabSyncService.getBranch(repoId, BRANCH).commitSha();
    }

    /** 重读任务行：断言状态时不能用手里的旧对象，那是断言「我以为写进去了」。 */
    private CodeGenTask task(Fixture f) {
        return codeGenTaskRepository.findById(f.task().getId()).orElseThrow();
    }

    private int commitCalls() {
        return (int) gitLabApiClient.callLog().stream()
                .filter(c -> c.startsWith("commitFiles"))
                .count();
    }

    // ---------- 出口一：内容对得上 → 认领 ----------

    @Test
    void 回查一致_认领为COMMITTED_且不调提交接口() {
        Fixture f = fixture(expected("class A {}", "class B {}"), true);
        makeStale(f.outbox());
        String head = branchHead(f.repoId());
        int commitsBefore = commitCalls();

        recoveryJob.recover();

        CodegenPublishOutbox row = outboxService.requireById(f.outbox().getId());
        assertEquals(OutboxState.COMMITTED, row.getState(),
                "分支上的内容逐字节对得上，这次提交就是我的，必须认领而不是重投");
        assertEquals(head, row.getCommitSha(),
                "认领时记的 sha 必须是回查到的那一次，不能凭空造");
        assertEquals(OutboxStep.COMMITTED, row.getStep(), "MR 还没建，step 应停在 COMMITTED");
        assertEquals(commitsBefore, commitCalls(),
                "认领路径绝不能再调提交接口——重投会造出第二个 commit，同一份改动出现两次");

        CodeGenTask task = codeGenTaskRepository.findById(f.task().getId()).orElseThrow();
        assertEquals(CodeGenStatus.PUSHED, task.getStatus(),
                "认领成功后任务必须推进到 PUSHED，否则页面还停在「已生成」");
        assertEquals(head, task.getCommitSha(), "任务行也要带上认领到的 sha");
    }

    @Test
    void 回查一致_必须落审计() {
        Fixture f = fixture(expected("class A {}", "class B {}"), true);
        makeStale(f.outbox());

        recoveryJob.recover();

        List<String> actions = auditActions(f);
        assertTrue(actions.contains("CODEGEN_COMMIT_VERIFIED"),
                "认领是一次状态变更，必须留痕。没有审计的话，「谁把它改成已推送的」就无从回答。实际："
                        + actions);
        assertTrue(auditLogRepository.findAll().stream()
                        .filter(l -> f.requirement().getId().equals(l.getRequirementId()))
                        .filter(l -> "CODEGEN_COMMIT_VERIFIED".equals(l.getAction()))
                        .anyMatch(l -> l.getDetailJson() != null && l.getDetailJson().contains("sha")),
                "审计里要带回查到的 sha 与比对结论，否则事后无法复核");
    }

    private List<String> auditActions(Fixture f) {
        return auditLogRepository.findAll().stream()
                .filter(l -> f.requirement().getId().equals(l.getRequirementId()))
                .map(AuditLog::getAction)
                .toList();
    }

    // ---------- 出口二：内容对不上 → 终止，不重投 ----------

    @Test
    void 回查不一致_标FAILED_TERMINAL_不重投() {
        Expected expected = expected("class A {}", "class B {}");
        Fixture f = fixture(expected, false);
        // 分支上只有一个文件，而且内容被人改过。
        gitLabSyncService.commitFiles(f.repoId(), BRANCH,
                List.of(new CommitPublisher.FileBlob("create", "src/main/java/A.java",
                        "class A { /* 有人手改过 */ }")),
                "[REQ-RECOVER] 别人改的", new CommitPublisher.GitAuthor("张开发", "l@abc-bank.com"));
        makeStale(f.outbox());
        int commitsBefore = commitCalls();

        recoveryJob.recover();

        CodegenPublishOutbox row = outboxService.requireById(f.outbox().getId());
        assertEquals(OutboxState.FAILED_TERMINAL, row.getState(),
                "分支上有同名文件但内容对不上：此时重投会把别人的改动冲掉，只能交人工核对");
        assertEquals(commitsBefore, commitCalls(), "终止路径同样不许重投");
        assertNotNull(row.getLastError());
        assertTrue(row.getLastError().contains("核对") || row.getLastError().contains("不符"),
                "错误文案要说清「需人工核对」，而不是笼统的失败。实际：" + row.getLastError());
        assertEquals(CodeGenStatus.FAILED, task(f).getStatus(),
                "查清了「对不上」就得落失败态，不能让任务一直停在「提交待核对」——"
                        + "那会一直提示用户再点一次核对，而结论刚刚才写出来");
    }

    // ---------- 出口三：分支上什么都没有 → 可重试，但不自动重投 ----------

    @Test
    void 分支为空_走重试() {
        Fixture f = fixture(expected("class A {}", "class B {}"), false);
        makeStale(f.outbox());
        int commitsBefore = commitCalls();

        recoveryJob.recover();

        CodegenPublishOutbox row = outboxService.requireById(f.outbox().getId());
        assertEquals(OutboxState.FAILED_RETRYABLE, row.getState(),
                "预期文件一个都不在分支上：那次提交确实没落地，应退回可重试，而不是当成失败终止");
        assertNull(row.getNextRetryAt(),
                "不能再排自动回查：核对已经查清「一个文件都没落地」，再查一遍还是同一个空分支，"
                        + "只会把 attempt 和审计表一起刷满。人想重试随时可以点，系统不该自己排");
        assertEquals(CodeGenStatus.FAILED, task(f).getStatus(),
                "核对出「没落地」之后任务必须离开「提交待核对」：状态是给人看的，查清了就得说清");
        assertEquals(commitsBefore, commitCalls(),
                "恢复任务自己不做重投：重投是「替用户决定再提交一次」，应由人工触发的重试完成");
    }

    // ---------- 只碰超时的那一行 ----------

    @Test
    void 只处理超时的SENDING_不碰刚写入的() {
        Fixture fresh = fixture(expected("class A {}", "class B {}"), true);
        // 不 makeStale：这行还在「正常提交窗口」内，可能此刻正有一个请求在飞。
        int attemptBefore = outboxService.requireById(fresh.outbox().getId()).getAttempt();

        recoveryJob.recover();

        CodegenPublishOutbox row = outboxService.requireById(fresh.outbox().getId());
        assertEquals(OutboxState.SENDING, row.getState(),
                "刚写进去的 SENDING 行可能正被正常请求端着，抢过来回查会把正常链路判错");
        assertEquals(attemptBefore, row.getAttempt(), "被跳过就不该消耗 attempt");
    }

    // ---------- 并发：同一行只能被认领一次 ----------

    @Test
    void 乐观锁_并发处理同一行只有一次成功() throws Exception {
        Fixture f = fixture(expected("class A {}", "class B {}"), true);
        CodegenPublishOutbox row = outboxService.requireById(f.outbox().getId());
        int attempt = row.getAttempt();
        // 这条用例考的是<b>乐观锁</b>，不是排期闸门：把超时基准推到未来，让「是不是还可能在路上」
        // 这道闸门整体放行，于是四个线程真正抢的就只剩 attempt。否则大家都会被时间闸门挡住，
        // 断言 1 个赢家会变成 0 个赢家——那测的就不是锁了。
        Instant gateOpen = Instant.now().plusSeconds(3600);

        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger();
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    start.await();
                    if (outboxService.claimForRecovery(row.getId(), attempt, gateOpen)) {
                        winners.incrementAndGet();
                    }
                    return null;
                });
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS), "并发认领超时");
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, winners.get(),
                "多个实例同时扫到同一行时只有一次认领应当成功（条件更新 attempt），"
                        + "否则两个实例各回查一遍、各写一次审计");
        assertEquals(attempt + 1, outboxService.requireById(row.getId()).getAttempt());
    }

    // ---------- 口子二：代码进了仓库但 MR 没建 ----------

    @Test
    void MR未建_补建MR且不重投代码() {
        Fixture f = fixture(expected("class A {}", "class B {}"), true);
        outboxService.markCommitted(f.outbox().getId(), branchHead(f.repoId()));
        outboxService.markMrPending(f.outbox().getId());
        makeStale(outboxService.requireById(f.outbox().getId()));
        int commitsBefore = commitCalls();

        recoveryJob.recover();

        CodegenPublishOutbox row = outboxService.requireById(f.outbox().getId());
        assertEquals(OutboxStep.MR_CREATED, row.getStep(),
                "代码已在仓库里但 MR 缺失时，恢复任务必须把 MR 补上——否则页面停在「已推送分支」，"
                        + "没有任何 review 入口，也没有东西会去补");
        assertNotNull(row.getMrIid(), "补建后要记下 MR iid");
        assertEquals(commitsBefore, commitCalls(), "这一步只补 MR，绝不能重投代码");
        assertEquals(OutboxState.COMMITTED, row.getState(),
                "markMrCreated 只改 step 不改 state：跑完全程 state 仍是 COMMITTED，"
                        + "「做完了」只能看 step");

        CodeGenTask task = codeGenTaskRepository.findById(f.task().getId()).orElseThrow();
        assertEquals(CodeGenStatus.MR_CREATED, task.getStatus());
        assertNotNull(task.getMrUrl());
    }

    @Test
    void MR已建_不再重复处理() {
        Fixture f = fixture(expected("class A {}", "class B {}"), true);
        outboxService.markCommitted(f.outbox().getId(), branchHead(f.repoId()));
        outboxService.markMrPending(f.outbox().getId());
        outboxService.markMrCreated(f.outbox().getId(), "77", "https://gitlab/mr/77");
        makeStale(outboxService.requireById(f.outbox().getId()));
        int commitsBefore = commitCalls();

        recoveryJob.recover();

        CodegenPublishOutbox row = outboxService.requireById(f.outbox().getId());
        assertEquals("77", row.getMrIid(), "已建好的 MR 不能被覆盖成另一个 iid");
        assertEquals(OutboxStep.MR_CREATED, row.getStep());
        assertEquals(commitsBefore, commitCalls());
    }

    // ---------- 手动核对（按钮路径） ----------

    @Test
    void 手动核对_一致则认领并留痕() {
        Fixture f = fixture(expected("class A {}", "class B {}"), true);
        String head = branchHead(f.repoId());
        int commitsBefore = commitCalls();

        PublishRecoveryJob.RecoveryOutcome outcome =
                recoveryJob.verifyAndClaim(f.task().getId(), null, "测试操作员");

        assertEquals(PublishRecoveryJob.RecoveryOutcome.CLAIMED, outcome);
        CodegenPublishOutbox row = outboxService.requireById(f.outbox().getId());
        assertEquals(OutboxState.COMMITTED, row.getState());
        assertEquals(head, row.getCommitSha());
        assertEquals(commitsBefore, commitCalls(), "核对不能顺手重投");
        assertTrue(auditActions(f).contains("CODEGEN_COMMIT_VERIFIED"),
                "点一下按钮就把状态改成通过、库里却没有任何留痕——这正是设计文档禁止的");
    }

    @Test
    void 手动核对_能查刚写入的行_而定时扫描不碰它() {
        Fixture f = fixture(expected("class A {}", "class B {}"), true);
        String head = branchHead(f.repoId());

        // 定时扫描先跑一遍：这一行是几十毫秒前刚 markSending 的，请求可能才发出，
        // 自动路径去查等于自己跟自己抢。
        recoveryJob.recover();
        assertEquals(OutboxState.SENDING, outboxService.requireById(f.outbox().getId()).getState(),
                "超时阈值以内的行不该被自动扫描碰，否则每轮扫描都在和刚发出的请求赛跑");

        // 用户点「核对提交」：他说的就是「现在查」，不该被后台的排期闸门挡住。
        PublishRecoveryJob.RecoveryOutcome outcome =
                recoveryJob.verifyAndClaim(f.task().getId(), null, "测试操作员");

        assertEquals(PublishRecoveryJob.RecoveryOutcome.CLAIMED, outcome,
                "两条路径共用同一套状态闸门，但排期只属于自动路径：人按自己的节奏查，"
                        + "否则「刚提交完、我怀疑没成功」这个最常见的场景反而查不了");
        assertEquals(head, outboxService.requireById(f.outbox().getId()).getCommitSha());
    }

    @Test
    void 手动核对_不一致则不认领() {
        Fixture f = fixture(expected("class A {}", "class B {}"), false);
        gitLabSyncService.commitFiles(f.repoId(), BRANCH,
                List.of(new CommitPublisher.FileBlob("create", "src/main/java/A.java", "别的内容")),
                "[REQ-RECOVER] 别人改的", new CommitPublisher.GitAuthor("张开发", "l@abc-bank.com"));

        PublishRecoveryJob.RecoveryOutcome outcome =
                recoveryJob.verifyAndClaim(f.task().getId(), null, "测试操作员");

        assertEquals(PublishRecoveryJob.RecoveryOutcome.MISMATCH, outcome);
        assertNotEquals(OutboxState.COMMITTED, outboxService.requireById(f.outbox().getId()).getState(),
                "对不上就不许认领——认领错了等于替一次来历不明的提交背书");
        assertTrue(auditActions(f).contains("CODEGEN_COMMIT_MISMATCH"),
                "核对失败也要留痕，否则用户不知道平台查过、结论是什么");
    }
}
