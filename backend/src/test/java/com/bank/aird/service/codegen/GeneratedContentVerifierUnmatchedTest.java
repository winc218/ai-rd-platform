package com.bank.aird.service.codegen;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.identity.RepoReadTokenResolver;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * P7：对账差额（{@code unmatched}）——「平台没看哪些文件」必须是一条可查的事实，
 * <b>但永远不是一条罪名</b>。
 *
 * <p><b>这一批最容易写歪的地方就一个</b>：把它接成门禁（"有包外文件就不通过"）。
 * 人可能真有格式修复、资源文件、别人合并进来的内容——判失败只会逼人把这些藏起来，
 * 而藏起来比多推几个文件危险得多。所以 AC1/AC8/AC12 都在钉"判定不变、只是多一句话"。</p>
 *
 * <p>第二个容易写歪的：把 {@code UNKNOWN} / {@code TRUNCATED} 渲染成「0 个」或
 * 「全部在核对范围内」。本仓在这个坑里栽过四次，这里每次都用"断言不许出现某个词"来钉。</p>
 */
@SpringBootTest
class GeneratedContentVerifierUnmatchedTest {

    private static final String BASE = "base1234567890base1234567890base12345678";
    private static final String CODE = "c0de1111aaaa2222bbbb3333cccc4444dddd5555";
    private static final String BRANCH = "feature/REQ-UNMATCHED";
    private static final String PATH_A = "src/main/java/com/bank/gen/AService.java";
    private static final String PATH_B = "src/main/java/com/bank/gen/BService.java";
    private static final String PATH_EXTRA = "src/main/java/com/bank/gen/Extra.java";
    private static final String CONTENT_A = "package com.bank.gen;\n\npublic class AService {\n}\n";
    private static final String CONTENT_B = "package com.bank.gen;\n\npublic class BService {\n}\n";

    @Autowired
    private GeneratedContentVerifier verifier;
    @Autowired
    private GeneratedFileStore fileStore;
    @Autowired
    private LocalAgentGenCoordinator coordinator;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private CodeGenVerifyRecordRepository verifyRecordRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private RepoService repoService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private IdGenerator idGenerator;

    @SpyBean
    private GitLabSyncService gitLabSyncService;
    @SpyBean
    private GitLabApiClient gitLabApiClient;
    /** P6-2 之后对账入口先要读凭据；测试环境没有全局 Token，给个固定值（本类测的是差额）。 */
    @SpyBean
    private RepoReadTokenResolver tokenResolver;

    @BeforeEach
    void resetMock() {
        gitLabApiClient.resetMock();
        doReturn("test-read-token").when(tokenResolver).requireToken(any(), any(), anyString());
        // 作者邮箱必须与 fixture 里的牵头人一致：本类的 AC1/AC2 走真实的 verifyBranchAndCommit，
        // 它会用同一个 getCommit 读 author 做一致性校验（桩不能给一个"别人"的邮箱）。
        doReturn(new GitLabApiClient.CommitInfo(true, CODE, "张开发", "unmatched-leader@abc-bank.com",
                "张开发", "unmatched-leader@abc-bank.com", "feat: x", 1, java.util.List.of()))
                .when(gitLabSyncService).getCommit(any(), anyString(), any());
    }

    // ---------- AC1 + AC9：端到端，多推 1 个文件仍然通过 ----------

    @Test
    @DisplayName("AC1/AC9 多推 1 个包外文件 → 仍然通过，reason 多一句；compare 恰好一次、读取次数==包内文件数")
    void extraFileDoesNotBlockAndCompareHappensOnce() {
        Fixture f = fixture("extra");
        // 真走 verifyBranchAndCommit（不 stub），用 mock 播种：变更 = A、B + 一个包外的 Extra
        gitLabApiClient.simulateMockBranch(f.repoKey(), BRANCH, CODE);
        gitLabApiClient.simulateMockCommit(f.repoKey(), CODE, BRANCH,
                "张开发", "unmatched-leader@abc-bank.com", "张开发", "unmatched-leader@abc-bank.com",
                "feat: x", List.of(PATH_A, PATH_B, PATH_EXTRA));
        gitLabApiClient.simulateMockCompare(f.repoKey(), BASE, CODE, List.of(PATH_A, PATH_B, PATH_EXTRA));
        doReturn(CONTENT_A).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_A), any());
        doReturn(CONTENT_B).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_B), any());

        coordinator.verify(f.taskId(), f.leaderId(), "张开发");

        CodeGenTask task = codeGenTaskRepository.findById(f.taskId()).orElseThrow();
        assertEquals(CodeGenStatus.VERIFIED, task.getStatus(),
                "多推一个包外文件**不许**影响放行：" + task.getVerifyReason());
        assertTrue(task.getVerifyReason().contains("另有 1 个文件不在核对范围"),
                "但必须说出来：" + task.getVerifyReason());
        assertTrue(task.getVerifyReason().contains(PATH_EXTRA), task.getVerifyReason());

        CodeGenVerifyRecord record = latestRecord(f.taskId());
        assertEquals("KNOWN", record.getUnmatchedState());
        assertNotNull(record.getUnmatchedFiles());
        assertTrue(record.getUnmatchedFiles().contains(PATH_EXTRA));
        assertFalse(record.getUnmatchedFiles().contains(PATH_A), "包内文件不是差额：" + record.getUnmatchedFiles());

        // AC9：不新增调用
        verify(gitLabApiClient, times(1)).compare(anyString(), anyString(), anyString(), any());
        verify(gitLabSyncService, times(2)).getFileContent(anyLong(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("AC9② 无基线 → compare 一次都不许调")
    void withoutBaseCompareIsNeverCalled() {
        Fixture f = fixture("nobase");
        gitLabApiClient.simulateMockBranch(f.repoKey(), BRANCH, CODE);
        gitLabApiClient.simulateMockCommit(f.repoKey(), CODE, BRANCH,
                "张开发", "unmatched-leader@abc-bank.com", "张开发", "unmatched-leader@abc-bank.com",
                "feat: x", List.of(PATH_A));
        doReturn(CONTENT_A).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_A), any());
        doReturn(CONTENT_B).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_B), any());
        // 把基线清掉，走退化路径
        CodeGenTask t = codeGenTaskRepository.findById(f.taskId()).orElseThrow();
        t.setBaseSha(null);
        t.setBaseRef(null);
        codeGenTaskRepository.save(t);

        coordinator.verify(f.taskId(), f.leaderId(), "张开发");

        verify(gitLabApiClient, times(0)).compare(anyString(), anyString(), anyString(), any());
        assertEquals("UNKNOWN", latestRecord(f.taskId()).getUnmatchedState());
    }

    // ---------- AC2：已经失败了也要列差额 ----------

    @Test
    @DisplayName("AC2 内容被改 + 多推 1 个 → 判失败，但差额照样列出来")
    void failureStillReportsUnmatched() {
        Fixture f = fixture("both");
        gitLabApiClient.simulateMockBranch(f.repoKey(), BRANCH, CODE);
        gitLabApiClient.simulateMockCommit(f.repoKey(), CODE, BRANCH,
                "张开发", "unmatched-leader@abc-bank.com", "张开发", "unmatched-leader@abc-bank.com",
                "feat: x", List.of(PATH_A, PATH_B, PATH_EXTRA));
        gitLabApiClient.simulateMockCompare(f.repoKey(), BASE, CODE, List.of(PATH_A, PATH_B, PATH_EXTRA));
        doReturn(CONTENT_A.replace("AService", "X")).when(gitLabSyncService)
                .getFileContent(anyLong(), anyString(), eq(PATH_A), any());
        doReturn(CONTENT_B).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_B), any());

        coordinator.verify(f.taskId(), f.leaderId(), "张开发");

        CodeGenTask task = codeGenTaskRepository.findById(f.taskId()).orElseThrow();
        assertEquals(CodeGenStatus.BLOCKED_VERIFY_FAILED, task.getStatus());
        assertTrue(task.getVerifyReason().contains("被改动"), task.getVerifyReason());
        assertTrue(task.getVerifyReason().contains("不在核对范围"),
                "两条线都要留：不许因为「反正不通过」就把差额吞掉：" + task.getVerifyReason());
    }

    // ---------- AC3 / AC4 / AC6 / AC7：四态 ----------

    @Test
    @DisplayName("AC3 无基线 → UNKNOWN，文案含「无法判断」，不许出现「0 个」「均在核对范围内」")
    void withoutBaseIsUnknown() {
        Fixture f = fixture("unknown-base");
        stubReads(f);
        GeneratedContentVerifier.ContentCheck check =
                verifier.verify(f.taskId(), f.repoId(), CODE, 7L, null, false, false);

        assertEquals(GeneratedContentVerifier.UnmatchedState.UNKNOWN, check.unmatched().state());
        String text = GeneratedContentVerifier.unmatchedReason(check.unmatched());
        assertTrue(text.contains("无法判断"), text);
        assertFalse(text.contains("0 个"), "把未知渲染成 0 个是本仓栽过四次的坑：" + text);
        assertFalse(text.contains("均在核对范围内"), text);
        assertFalse(check.failed(), "差额不参与判定");
    }

    @Test
    @DisplayName("AC4 变更清单读不到（null）→ UNKNOWN，不许落成 KNOWN + 空列表")
    void missingChangedListIsUnknownNotKnown() {
        Fixture f = fixture("unknown-cmp");
        stubReads(f);
        GeneratedContentVerifier.ContentCheck check =
                verifier.verify(f.taskId(), f.repoId(), CODE, 7L, null, false, true);

        assertEquals(GeneratedContentVerifier.UnmatchedState.UNKNOWN, check.unmatched().state(),
                "有基线但清单为 null：这是「没读到」，不是「一个都没变」");
        assertTrue(check.unmatched().paths().isEmpty());
        assertTrue(GeneratedContentVerifier.unmatchedReason(check.unmatched()).contains("这不是「没有」"));
    }

    @Test
    @DisplayName("AC5 删除项在包内 → 出现在变更清单里也不算差额")
    void deleteItemIsNotUnmatched() {
        Fixture f = fixture("delete");
        String gone = "src/main/java/com/bank/gen/Gone.java";
        fileStore.saveForTask(f.taskId(), List.of(
                new PlatformGenCoordinator.GenArtifact(PATH_A, "AService", CONTENT_A, false, "CREATE"),
                new PlatformGenCoordinator.GenArtifact(gone, "Gone", null, false, "DELETE")));
        doReturn(CONTENT_A).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_A), any());
        doReturn(null).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(gone), any());

        GeneratedContentVerifier.ContentCheck check =
                verifier.verify(f.taskId(), f.repoId(), CODE, 7L, List.of(PATH_A, gone), true, true);

        assertTrue(check.unmatched().paths().isEmpty(),
                "删除项在 manifest 里，分支上确实删了它 → 它是包内文件，不是「平台没看的」："
                        + check.unmatched().paths());
        assertEquals(GeneratedContentVerifier.UnmatchedState.KNOWN, check.unmatched().state());
    }

    @Test
    @DisplayName("AC6 没落库产物 → NOT_APPLICABLE，且不额外加话")
    void noStoredFilesIsNotApplicable() {
        Fixture f = fixture("noapplied");
        fileStore.saveForTask(f.taskId(), List.of());

        GeneratedContentVerifier.ContentCheck check =
                verifier.verify(f.taskId(), f.repoId(), CODE, 7L, List.of(PATH_A), true, true);

        assertFalse(check.applied());
        assertEquals(GeneratedContentVerifier.UnmatchedState.NOT_APPLICABLE, check.unmatched().state());
        assertNull(GeneratedContentVerifier.unmatchedReason(check.unmatched()),
                "不适用就一个字都不该多说——理由里加一句「不适用」只会稀释真正的结论");
        assertFalse(check.failed());
    }

    @Test
    @DisplayName("AC7 上游截断 → TRUNCATED，文案必须说「不完整」")
    void truncatedIsExplicit() {
        Fixture f = fixture("truncated");
        stubReads(f);
        GeneratedContentVerifier.ContentCheck check = verifier.verify(
                f.taskId(), f.repoId(), CODE, 7L, List.of(PATH_A, PATH_B, PATH_EXTRA), false, true);

        assertEquals(GeneratedContentVerifier.UnmatchedState.TRUNCATED, check.unmatched().state());
        String text = GeneratedContentVerifier.unmatchedReason(check.unmatched());
        assertTrue(text.contains("不完整"), text);
        assertTrue(text.contains("可能还有遗漏"), text);
        assertEquals(List.of(PATH_EXTRA), check.unmatched().paths(), "已列出的那部分照给");
    }

    // ---------- AC12：通过的结论后面追加一句，不改判定 ----------

    @Test
    @DisplayName("AC12 passReason 追加差额句；差额本身不改变 failed()")
    void passReasonCarriesUnmatchedButDoesNotFail() {
        Fixture f = fixture("passreason");
        stubReads(f);
        GeneratedContentVerifier.ContentCheck check = verifier.verify(
                f.taskId(), f.repoId(), CODE, 7L, List.of(PATH_A, PATH_B, PATH_EXTRA), true, true);

        assertFalse(check.failed(), "有差额也不许判失败");
        String pass = GeneratedContentVerifier.passReason(check);
        assertTrue(pass.contains("2 个文件与平台生成内容一致"), pass);
        assertTrue(pass.contains("另有 1 个文件不在核对范围"), pass);
    }

    @Test
    @DisplayName("落库文本：超过 2000 字符要截断，并且把真数说出来")
    void unmatchedTextIsCappedWithRealCount() {
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            many.add("src/main/java/com/bank/gen/VeryLongGeneratedClassNameForCap" + i + ".java");
        }
        String text = LocalAgentGenCoordinator.joinUnmatched(GeneratedContentVerifier.UnmatchedSet.known(many));

        assertTrue(text.length() <= 2060, "落库文本不能无限长：" + text.length());
        assertTrue(text.contains("等 200 个"), "截断也要说出真数：" + text.substring(Math.max(0, text.length() - 40)));
    }

    // ---------- AC13：absent 项在回查里算 matched（判据必须是 changeHint，不是 diffKind） ----------

    @Test
    @DisplayName("AC13 absent 项（模型声明删、基线里也没有）在回查里算 matched")
    void absentItemIsMatchedNotMismatched() {
        Fixture f = fixture("absent-ac13");
        String gone = "src/main/java/com/bank/gen/Gone.java";
        fileStore.saveForTask(f.taskId(), List.of(
                new PlatformGenCoordinator.GenArtifact(PATH_A, "AService", CONTENT_A, false, "CREATE"),
                new PlatformGenCoordinator.GenArtifact(gone, "Gone", null, false, "DELETE")));
        doReturn(CONTENT_A).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_A), any());
        // 分支上没有这个文件；基线里也没有（导出侧会把它写成 diffKind=absent）
        doReturn(null).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(gone), any());

        GeneratedContentVerifier.ContentCheck check =
                verifier.verify(f.taskId(), f.repoId(), CODE, 7L, List.of(PATH_A), true, true);

        assertTrue(check.matched().contains(gone),
                "「模型说删、分支上确实没有」= 正确状态 → matched：" + check);
        assertFalse(check.mismatched().contains(gone),
                "若有人把判据从 changeHint 改成 diffKind，absent 会掉进「被改动」——这条就是那道护栏");
        assertFalse(check.missing().contains(gone), "基线里没有、分支上也没有 ≠ 缺失");
        assertFalse(check.failed());
    }

    // ==================== 脚手架 ====================

    private record Fixture(Long taskId, Long repoId, Long leaderId, String repoKey) {
    }

    private CodeGenVerifyRecord latestRecord(Long taskId) {
        List<CodeGenVerifyRecord> rows = verifyRecordRepository.findByCodeGenTaskIdOrderByVerifyTimeDesc(taskId);
        assertFalse(rows.isEmpty(), "回查必须留一条记录");
        return rows.get(0);
    }

    private void stubReads(Fixture f) {
        doReturn(CONTENT_A).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_A), any());
        doReturn(CONTENT_B).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_B), any());
    }

    private Fixture fixture(String tag) {
        Repo repo = repoService.create(new RepoCreateRequest("仓库" + tag,
                "unmatched-" + tag + "-" + idGenerator.nextId(),
                "http://gitlab.intra/x/" + tag + ".git", null, "main", "职责" + tag,
                "Java17", RepoType.BACKEND, "TOKEN", null, null));
        Requirement req = new Requirement();
        req.setId(idGenerator.nextId());
        req.setCode("REQ-UNMATCHED-" + tag + "-" + req.getId());
        req.setTitle("差额需求 " + tag);
        req.setStatus(RequirementStatus.CODE_GEN_REVIEWING);
        req.setCreatedAt(Instant.now());
        req.setUpdatedAt(Instant.now());
        requirementRepository.save(req);

        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail("unmatched-leader@abc-bank.com");
        dev.setGitEmailVerified(true);
        dev = userRepository.save(dev);

        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(req.getId());
        task.setMode(CodeGenMode.LOCAL);
        task.setStatus(CodeGenStatus.VERIFYING);
        task.setRepoId(repo.getId());
        task.setBranchName(BRANCH);
        task.setCommitSha(CODE);
        task.setBaseRef("main");
        task.setBaseSha(BASE);
        task.setLeaderId(dev.getId());
        task.setRetryRound(0);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        codeGenTaskRepository.save(task);

        fileStore.saveForTask(task.getId(), List.of(
                new PlatformGenCoordinator.GenArtifact(PATH_A, "AService", CONTENT_A, false, "CREATE"),
                new PlatformGenCoordinator.GenArtifact(PATH_B, "BService", CONTENT_B, false, "CREATE")));
        return new Fixture(task.getId(), repo.getId(), dev.getId(), repo.getRepoKey());
    }
}
