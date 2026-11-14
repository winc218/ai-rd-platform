package com.bank.aird.service.codegen;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.codegen.CodeGenOutboxVO;
import com.bank.aird.dto.codegen.CommitVerifyVO;
import com.bank.aird.dto.repo.RepoCreateRequest;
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
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 发布记录的<b>只读</b>比对（{@code GET /api/v1/code-gen/tasks/{id}/outbox}）
 * 与「核对提交」回执里的 {@code verifiedNow}。
 *
 * <p><b>为什么必须单独有一套只读路径</b>：{@code verify-commit} 在成功路径上是短路的——
 * outbox 一旦 {@code COMMITTED} 就回 {@code CLAIMED}，一次比对都不跑。短路本身是对的
 * （⑤ 成功后开发人员会继续往这条分支 push，那时分支内容必然不再等于期望文件集，
 * 真比对会判 MISMATCH 并把正常任务标成失败），但它带来一个洞：
 * <b>外部没有任何办法看到「平台当初打算提交哪些文件、现在分支上又是什么」</b>。
 * 判据只能退化成「任务有个 commitSha」，那是推断。
 *
 * <p>本类钉两件事，缺一件这个洞就还在：</p>
 * <ol>
 *   <li>只读比对如实反映分支现状（一致 / 不同 / 取不到），
 *       <b>但一个状态都不改</b>——它不写 outbox、不写任务行、不写审计；</li>
 *   <li>回执诚实：短路时说 {@code verifiedNow=false}，真跑了比对才说 {@code true}。
 *       没有这个字段，下一个人还得去翻审计表才能发现「这次根本没查」。</li>
 * </ol>
 */
@SpringBootTest
class PublishOutboxInspectionTest {

    private static final long ID_BASE = 880000L;
    private static final long ID_SPAN = 9_000L;
    private static final String BRANCH = "feature/REQ-INSPECT";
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
                           CodegenPublishOutbox outbox, Expected expected) {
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
     * 造一条已认领（{@code COMMITTED}）的现场——这正是短路会发生的那种行，
     * 也正是「开发人员已经在这条分支上继续干活」的那种行。
     */
    private Fixture fixtureCommitted(Expected expected, boolean commitToBranch) {
        long id = ID_BASE + SEQ.incrementAndGet();
        User owner = userRepository.findByUsername("dev").orElseThrow();

        Requirement req = new Requirement();
        req.setId(id);
        req.setCode("REQ-INSPECT-" + id);
        req.setTitle("只读比对需求");
        req.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        req.setCreatedAt(Instant.now());
        req.setUpdatedAt(Instant.now());
        requirementRepository.save(req);

        var repo = repoService.create(new RepoCreateRequest("只读比对仓库" + id, "inspect" + id,
                "http://gitlab.intra/x/inspect.git", null, "main", "职责", "Java17",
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
        // ⑤ 正常走完的样子：outbox 已认领、任务已 PUSHED。
        outboxService.markCommitted(outbox.getId(), "sha-of-my-commit-0001");
        CodeGenTask pushed = codeGenTaskRepository.findById(task.getId()).orElseThrow();
        pushed.setStatus(CodeGenStatus.PUSHED);
        codeGenTaskRepository.save(pushed);

        return new Fixture(req, repo.getId(), pushed,
                outboxService.requireById(outbox.getId()), expected);
    }

    private void commit(Long repoId, Expected expected) {
        List<CommitPublisher.FileBlob> blobs = expected.contents().entrySet().stream()
                .map(e -> new CommitPublisher.FileBlob("create", e.getKey(), e.getValue()))
                .toList();
        gitLabSyncService.commitFiles(repoId, BRANCH, blobs, "[REQ-INSPECT] 初始提交",
                new CommitPublisher.GitAuthor("张开发", "platform-leader@abc-bank.com"));
    }

    private long auditCount(Fixture f) {
        return auditLogRepository.findAll().stream()
                .filter(l -> f.requirement().getId().equals(l.getRequirementId()))
                .count();
    }

    private int commitCalls() {
        return (int) gitLabApiClient.callLog().stream()
                .filter(c -> c.startsWith("commitFiles"))
                .count();
    }

    // ---------- 一、只读比对：如实反映分支现状 ----------

    @Test
    void 只读比对_内容一致_返回MATCHED且逐项列出期望文件() {
        Fixture f = fixtureCommitted(expected("class A {}", "class B {}"), true);

        CodeGenOutboxVO vo = recoveryJob.inspect(f.task().getId());

        assertNotNull(vo, "已认领的行也必须能查——只读端点不给查，判据①就只能靠推断");
        assertEquals(CodeGenOutboxVO.CONCLUSION_MATCHED, vo.conclusion());
        assertEquals(2, vo.expectedCount());
        assertEquals(2, vo.matched());
        assertEquals(0, vo.different());
        assertEquals(0, vo.missing());
        assertEquals(2, vo.expected().size(), "期望文件集必须逐个列出来，不能只给个总数");
        assertEquals("src/main/java/A.java", vo.expected().get(0).path());
        assertNotNull(vo.expected().get(0).contentSha256(), "没有内容哈希就不叫判据");
        assertEquals(2, vo.files().size());
        assertEquals(CodeGenOutboxVO.FileComparisonVO.STATUS_MATCHED, vo.files().get(0).status());
        assertEquals(vo.expected().get(0).contentSha256(), vo.files().get(0).actualSha256(),
                "一致时实际哈希应与期望相同，用户能自己核对");
    }

    @Test
    void 只读比对_内容不同_如实报不同_但一个状态都不改() {
        Fixture f = fixtureCommitted(expected("class A {}", "class B {}"), true);
        // 开发人员在这条分支上继续 push 了自己的改动——这是故事级工作流的正题，
        // 不是故障。只读端点必须如实说「不同」，同时不把它当失败。
        gitLabSyncService.commitFiles(f.repoId(), BRANCH,
                List.of(new CommitPublisher.FileBlob("update", "src/main/java/A.java", "我自己改的")),
                "[REQ-INSPECT] 我继续开发", new CommitPublisher.GitAuthor("张开发",
                        "platform-leader@abc-bank.com"));

        CodegenPublishOutbox before = outboxService.requireById(f.outbox().getId());
        CodeGenTask taskBefore = codeGenTaskRepository.findById(f.task().getId()).orElseThrow();
        long auditsBefore = auditCount(f);
        int commitsBefore = commitCalls();

        CodeGenOutboxVO vo = recoveryJob.inspect(f.task().getId());

        assertEquals(CodeGenOutboxVO.CONCLUSION_MISMATCH, vo.conclusion(),
                "现在分支上确实不是那一批了，必须说出来");
        assertEquals(1, vo.matched());
        assertEquals(1, vo.different());
        assertEquals(0, vo.missing());
        assertEquals(CodeGenOutboxVO.FileComparisonVO.STATUS_DIFFERENT, vo.files().get(0).status());

        // ===== 下面这五条是本测试的重点：它是一个查询，不是一次判定 =====
        CodegenPublishOutbox after = outboxService.requireById(f.outbox().getId());
        assertEquals(before.getState(), after.getState(),
                "查询不许改 outbox 状态——一改就把「我现在想看看」变成了「我做了个判定」");
        assertEquals(before.getStep(), after.getStep(), "step 也不许动");
        assertEquals(before.getCommitSha(), after.getCommitSha(), "已认领的 sha 不许被查询覆盖");
        CodeGenTask taskAfter = codeGenTaskRepository.findById(f.task().getId()).orElseThrow();
        assertEquals(taskBefore.getStatus(), taskAfter.getStatus(),
                "任务状态不许改。开发人员改了分支内容就把任务标成失败，是把正常开发当成事故");
        assertEquals(CodeGenStatus.PUSHED, taskAfter.getStatus());
        assertNull(taskAfter.getErrorMessage(), "查询不许往任务上写错误摘要");
        assertEquals(auditsBefore, auditCount(f), "查询不许写审计——它不是一次判定，没有可留痕的结论");
        assertEquals(commitsBefore, commitCalls(), "查询绝不许顺手重投");
    }

    @Test
    void 只读比对_文件取不到算missing不different() {
        Fixture f = fixtureCommitted(expected("class A {}", "class B {}"), true);
        // 造一个「期望里有、分支上没有」的文件：直接在 outbox 的期望集里加一项。
        String extra = "src/main/java/Missing.java";
        outboxService.open(f.task().getId(), f.requirement().getId(), f.repoId(), BRANCH, "main",
                List.of(PublishOutboxService.OutboxFile.of(extra, "class Missing {}", "create")));
        // 上面 open 会新开一条；为让本用例只针对那一条，直接查最新行。
        CodegenPublishOutbox latest = outboxRepository.findAll().stream()
                .filter(o -> f.task().getId().equals(o.getCodeGenTaskId()))
                .max(java.util.Comparator.comparing(CodegenPublishOutbox::getId))
                .orElseThrow();

        CodeGenOutboxVO vo = recoveryJob.inspectRow(latest);

        assertEquals(CodeGenOutboxVO.CONCLUSION_NOT_LANDED, vo.conclusion());
        assertEquals(1, vo.missing(),
                "取不到内容必须记 missing。把它并进 different，等于把「我们不知道」当成「我们知道它错了」");
        assertEquals(0, vo.different());
        assertEquals(CodeGenOutboxVO.FileComparisonVO.STATUS_MISSING, vo.files().get(0).status());
        assertNull(vo.files().get(0).actualSha256(), "取不到就没有实际哈希，不许填一个占位值冒充");
    }

    @Test
    void 只读比对_分支不存在_返回BRANCH_MISSING而不是全部不同() {
        Fixture f = fixtureCommitted(expected("class A {}", "class B {}"), true);
        // 删掉分支：mock 客户端没有删除接口，直接换一条 outbox 指向不存在的分支。
        outboxService.open(f.task().getId(), f.requirement().getId(), f.repoId(),
                "feature/NEVER-CREATED", "main", f.expected().files());
        CodegenPublishOutbox latest = outboxRepository.findAll().stream()
                .filter(o -> f.task().getId().equals(o.getCodeGenTaskId()))
                .max(java.util.Comparator.comparing(CodegenPublishOutbox::getId))
                .orElseThrow();

        CodeGenOutboxVO vo = recoveryJob.inspectRow(latest);

        assertEquals(CodeGenOutboxVO.CONCLUSION_BRANCH_MISSING, vo.conclusion(),
                "分支不存在要说分支不存在，不能报成「文件内容全都不对」——那是两件事");
        assertEquals(2, vo.missing());
        assertEquals(0, vo.different());
    }

    @Test
    void 只读比对_没有期望文件集_返回NO_EXPECTED_FILES() {
        Fixture f = fixtureCommitted(expected("class A {}", "class B {}"), true);
        CodegenPublishOutbox row = outboxService.requireById(f.outbox().getId());
        row.setExpectedFileSet("[]");
        outboxRepository.save(row);

        CodeGenOutboxVO vo = recoveryJob.inspectRow(outboxService.requireById(row.getId()));

        assertEquals(CodeGenOutboxVO.CONCLUSION_NO_EXPECTED_FILES, vo.conclusion());
        assertEquals(0, vo.expectedCount());
        assertTrue(vo.files().isEmpty());
    }

    @Test
    void 只读比对_任务没有发布记录_返回null() {
        Fixture f = fixtureCommitted(expected("class A {}", "class B {}"), true);
        // 换一个没有 outbox 的任务 id
        assertNull(recoveryJob.inspect(f.task().getId() + 1_000_000L),
                "没有发布记录要说没有，不能造一条空记录出来");
    }

    // ---------- 二、回执诚实：verifiedNow ----------

    @Test
    void 短路回执_已认领的行_verifiedNow为false() {
        Fixture f = fixtureCommitted(expected("class A {}", "class B {}"), true);

        CommitVerifyVO vo = recoveryJob.verifyAndReport(f.task().getId(), null, "测试操作员");

        assertEquals("CLAIMED", vo.outcome());
        assertFalse(vo.verifiedNow(),
                "这条是短路回执：一次比对都没跑。说 true 就是骗人——"
                        + "下一个人会以为分支内容被核过了，实际只证明「它早就被认领过」");
    }

    @Test
    void 真跑比对_未认领的行_verifiedNow为true() {
        Fixture f = fixtureCommitted(expected("class A {}", "class B {}"), true);
        // 把 outbox 退回「提交结果未知」，让 verifyAndClaim 走真比对分支。
        CodegenPublishOutbox row = outboxService.requireById(f.outbox().getId());
        row.setState(OutboxState.SENDING);
        row.setCommitSha(null);
        outboxRepository.save(row);

        CommitVerifyVO vo = recoveryJob.verifyAndReport(f.task().getId(), null, "测试操作员");

        assertEquals("CLAIMED", vo.outcome(), "分支内容与期望一致，真比对应当认领");
        assertTrue(vo.verifiedNow(),
                "这一次真的逐文件比了哈希，必须如实说 true");
    }

    @Test
    void 真跑比对_内容不符_verifiedNow为true() {
        Fixture f = fixtureCommitted(expected("class A {}", "class B {}"), true);
        gitLabSyncService.commitFiles(f.repoId(), BRANCH,
                List.of(new CommitPublisher.FileBlob("update", "src/main/java/A.java", "别的内容")),
                "[REQ-INSPECT] 别人改的", new CommitPublisher.GitAuthor("张开发",
                        "platform-leader@abc-bank.com"));
        CodegenPublishOutbox row = outboxService.requireById(f.outbox().getId());
        row.setState(OutboxState.SENDING);
        row.setCommitSha(null);
        outboxRepository.save(row);

        CommitVerifyVO vo = recoveryJob.verifyAndReport(f.task().getId(), null, "测试操作员");

        assertEquals("MISMATCH", vo.outcome());
        assertTrue(vo.verifiedNow(), "比过了就是比过了，即使结论是「不符」");
    }

    @Test
    void 没有发布记录_verifiedNow为false() {
        Fixture f = fixtureCommitted(expected("class A {}", "class B {}"), true);

        CommitVerifyVO vo = recoveryJob.verifyAndReport(f.task().getId() + 1_000_000L,
                null, "测试操作员");

        assertEquals("NOT_APPLICABLE", vo.outcome());
        assertFalse(vo.verifiedNow(), "什么都没查，不能说查过了");
    }

    /** 短路路径不该产生 {@code COMMITTED}/{@code COMMITTED} 之外的位移。 */
    @Test
    void 短路回执_不改任何状态() {
        Fixture f = fixtureCommitted(expected("class A {}", "class B {}"), true);
        CodegenPublishOutbox before = outboxService.requireById(f.outbox().getId());
        long auditsBefore = auditCount(f);

        recoveryJob.verifyAndReport(f.task().getId(), null, "测试操作员");

        CodegenPublishOutbox after = outboxService.requireById(f.outbox().getId());
        assertEquals(before.getState(), after.getState());
        assertEquals(OutboxStep.COMMITTED, after.getStep());
        assertEquals(before.getCommitSha(), after.getCommitSha());
        assertEquals(auditsBefore, auditCount(f),
                "幂等回执不该再写一条「刚刚认领」的假审计");
    }
}
