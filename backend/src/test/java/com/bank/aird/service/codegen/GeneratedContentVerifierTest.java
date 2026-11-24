package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

/**
 * P3 内容对账：<b>「有差异」不等于「是这份」</b>。
 *
 * <p>这是路径C 形态1 的价值所在。改之前，人可以把平台的产物改两个字、或者干脆少推一个文件，
 * 回查照样绿——因为回查只比较"分支相对基线有没有差异"。三类结论必须分开，因为它们对应
 * 三种不同的动作：<b>被改动</b>要退回去或说明原因，<b>缺失</b>要补推，<b>一致</b>才放行。</p>
 *
 * <p>另外两条边界同样重要：</p>
 * <ul>
 *   <li><b>没落库就不判</b>（V42 之前的任务）：不能因为"没素材"把任务判失败；</li>
 *   <li><b>读不到 ≠ 不一致</b>：读取失败要抛（"没取得结论"），不能写成"你改坏了"——
 *       那会让人去改一份本来没问题的代码。</li>
 * </ul>
 */
@SpringBootTest
class GeneratedContentVerifierTest {

    private static final String CODE = "c0de1111aaaa2222bbbb3333cccc4444dddd5555";
    private static final String BRANCH = "feature/REQ-CONTENT";
    private static final String PATH_A = "src/main/java/com/bank/gen/AService.java";
    private static final String PATH_B = "src/main/java/com/bank/gen/BService.java";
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
    private RequirementRepository requirementRepository;
    @Autowired
    private RepoService repoService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private IdGenerator idGenerator;

    @SpyBean
    private GitLabSyncService gitLabSyncService;

    // ---------- 判据①：全一致 → 通过 ----------

    @Test
    @DisplayName("① 分支内容与产物全一致 → matched 全中、failed=false、理由写「N 个文件与平台生成内容一致」")
    void allMatchedPasses() {
        Fixture f = fixture("match");
        doReturn(CONTENT_A).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_A), any());
        doReturn(CONTENT_B).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_B), any());

        GeneratedContentVerifier.ContentCheck check =
                verifier.verify(f.taskId(), f.repoId(), CODE, 7L);

        assertTrue(check.applied(), "有落库产物就必须真的比过");
        assertEquals(2, check.matched().size());
        assertFalse(check.failed());
        assertTrue(GeneratedContentVerifier.passReason(check).contains("2 个文件"));
    }

    // ---------- 判据②：改一个字节 → 不通过且列出路径 ----------

    @Test
    @DisplayName("② 内容被改一个字节 → 不通过，理由里点名该路径")
    void oneByteChangedFailsAndNamesPath() {
        Fixture f = fixture("changed");
        doReturn(CONTENT_A.replace("AService", "AServiceX")).when(gitLabSyncService)
                .getFileContent(anyLong(), anyString(), eq(PATH_A), any());
        doReturn(CONTENT_B).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_B), any());

        GeneratedContentVerifier.ContentCheck check =
                verifier.verify(f.taskId(), f.repoId(), CODE, 7L);

        assertTrue(check.failed());
        assertEquals(List.of(PATH_A), check.mismatched());
        assertEquals(List.of(PATH_B), check.matched());
        String reason = GeneratedContentVerifier.failureReason(check);
        assertTrue(reason.contains(PATH_A), "必须点名是哪个文件被改了：" + reason);
        assertTrue(reason.contains("1 个文件被改动"), reason);
    }

    @Test
    @DisplayName("②' 只差行尾（CRLF vs LF）也算不一致——不做「差不多」判断")
    void crlfOnlyDifferenceIsStillMismatched() {
        Fixture f = fixture("crlf");
        // 内容一模一样，只是行尾换成 CRLF：git 会认为文件变了，平台也必须如实报
        doReturn(CONTENT_A.replace("\n", "\r\n")).when(gitLabSyncService)
                .getFileContent(anyLong(), anyString(), eq(PATH_A), any());
        doReturn(CONTENT_B).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_B), any());

        GeneratedContentVerifier.ContentCheck check =
                verifier.verify(f.taskId(), f.repoId(), CODE, 7L);

        assertTrue(check.failed(), "sha256 不同就是不一致；「差不多」这种判断在审计里等于没有判断");
        assertEquals(List.of(PATH_A), check.mismatched());
    }

    // ---------- 判据③：少推一个 → 不通过且写"缺失" ----------

    @Test
    @DisplayName("③ 少推一个文件 → missing 里点名，理由写「缺失」")
    void missingFileIsReportedAsMissing() {
        Fixture f = fixture("missing");
        doReturn(CONTENT_B).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_B), any());
        doReturn(null).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_A), any());

        GeneratedContentVerifier.ContentCheck check =
                verifier.verify(f.taskId(), f.repoId(), CODE, 7L);

        assertTrue(check.failed());
        assertEquals(List.of(PATH_A), check.missing());
        String reason = GeneratedContentVerifier.failureReason(check);
        assertTrue(reason.contains("缺失"), "「没推」和「改了」是两件事：" + reason);
        assertTrue(reason.contains(PATH_A), reason);
    }

    // ---------- 边界 ----------

    @Test
    @DisplayName("没有落库产物的任务（V42 之前）→ applied=false，不判失败")
    void noStoredFilesMeansNotApplied() {
        Fixture f = fixture("nostore");
        fileStore.saveForTask(f.taskId(), List.of());  // 清空

        GeneratedContentVerifier.ContentCheck check = verifier.verify(f.taskId(), f.repoId(), CODE, 7L);

        assertFalse(check.applied(), "没素材就不比——不能因为「没有内容」把任务判失败");
        assertFalse(check.failed());
    }

    @Test
    @DisplayName("读取失败 → 抛（没取得结论），绝不落成 mismatched")
    void readFailureIsNotMismatch() {
        Fixture f = fixture("readfail");
        doThrow(new BusinessException(500, "上游 500"))
                .when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_A), any());

        BusinessException e = assertThrows(BusinessException.class,
                () -> verifier.verify(f.taskId(), f.repoId(), CODE, 7L));

        assertEquals(502, e.getCode());
        assertTrue(e.getMessage().contains("无法判定"), e.getMessage());
        assertFalse(e.getMessage().contains("不一致"), "读不到不许说成不一致：" + e.getMessage());
    }

    // ---------- 判据④：接进回查（真的会因此不通过/通过） ----------

    @Test
    @DisplayName("④ 接进回查：内容被改动 → 任务判不通过，reason 点名路径")
    void verifyFailsWhenContentDiffers() {
        Fixture f = fixture("verify-fail");
        stubBranchVerifyPassed(f.repoId());
        doReturn(CONTENT_A.replace("AService", "X")).when(gitLabSyncService)
                .getFileContent(anyLong(), anyString(), eq(PATH_A), any());
        doReturn(CONTENT_B).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_B), any());

        coordinator.verify(f.taskId(), f.leaderId(), "张开发");

        CodeGenTask reloaded = codeGenTaskRepository.findById(f.taskId()).orElseThrow();
        assertEquals(CodeGenStatus.BLOCKED_VERIFY_FAILED, reloaded.getStatus(),
                "内容对不上就不许放行——这是路径C 形态1 的全部意义");
        assertTrue(reloaded.getVerifyReason().contains(PATH_A), reloaded.getVerifyReason());
        assertTrue(reloaded.getVerifyReason().contains("被改动"), reloaded.getVerifyReason());
        assertTrue(reloaded.getVerifyDetailJson().contains("contentMismatched"),
                "三类明细要进快照，界面才能显示：" + reloaded.getVerifyDetailJson());
    }

    @Test
    @DisplayName("④' 接进回查：内容全一致 → 判通过，reason 写「N 个文件与平台生成内容一致」")
    void verifyPassesWhenContentMatches() {
        Fixture f = fixture("verify-pass");
        stubBranchVerifyPassed(f.repoId());
        doReturn(CONTENT_A).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_A), any());
        doReturn(CONTENT_B).when(gitLabSyncService).getFileContent(anyLong(), anyString(), eq(PATH_B), any());

        coordinator.verify(f.taskId(), f.leaderId(), "张开发");

        CodeGenTask reloaded = codeGenTaskRepository.findById(f.taskId()).orElseThrow();
        assertEquals(CodeGenStatus.VERIFIED, reloaded.getStatus(), reloaded.getVerifyReason());
        assertTrue(reloaded.getVerifyReason().contains("2 个文件与平台生成内容一致"), reloaded.getVerifyReason());
    }

    // ==================== 脚手架 ====================

    private record Fixture(Long taskId, Long repoId, Long leaderId) {
    }

    private Fixture fixture(String tag) {
        Repo repo = repoService.create(new RepoCreateRequest("仓库" + tag, "content-" + tag + "-" + idGenerator.nextId(),
                "http://gitlab.intra/x/" + tag + ".git", null, "main", "职责" + tag,
                "Java17", RepoType.BACKEND, "TOKEN", null, null));
        Requirement req = new Requirement();
        req.setId(idGenerator.nextId());
        req.setCode("REQ-CONTENT-" + tag + "-" + req.getId());
        req.setTitle("内容对账需求 " + tag);
        req.setStatus(RequirementStatus.CODE_GEN_REVIEWING);
        req.setCreatedAt(Instant.now());
        req.setUpdatedAt(Instant.now());
        requirementRepository.save(req);

        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail("content-leader@abc-bank.com");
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
        task.setBaseSha("base1234");
        task.setLeaderId(dev.getId());
        task.setRetryRound(0);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        codeGenTaskRepository.save(task);

        fileStore.saveForTask(task.getId(), List.of(
                new PlatformGenCoordinator.GenArtifact(PATH_A, "AService", CONTENT_A, false, "CREATE"),
                new PlatformGenCoordinator.GenArtifact(PATH_B, "BService", CONTENT_B, false, "CREATE")));
        return new Fixture(task.getId(), repo.getId(), dev.getId());
    }

    /** 让「分支/commit/差异/身份」这一段先通过，测的才是内容对账这一段。 */
    private void stubBranchVerifyPassed(Long repoId) {
        GitLabSyncService.VerifyResult passed = new GitLabSyncService.VerifyResult(
                true, CODE, true, "变更文件数：2", true,
                "张开发", "content-leader@abc-bank.com", "张开发", "content-leader@abc-bank.com",
                Boolean.TRUE, null, "相对基线 main@base123 变更 2 个文件", 2, "main", "base1234");
        doReturn(passed).when(gitLabSyncService)
                .verifyBranchAndCommit(any(), any(), any(), any(), any(), any(), any());
        // 提交作者回查（放行后会去读，避免真的打网络）
        doReturn(new GitLabSyncService.CommitAuthorInfo(false, CODE, "张开发", "content-leader@abc-bank.com",
                "张开发", "content-leader@abc-bank.com", "feat: x"))
                .when(gitLabSyncService).getCommitAuthor(any(), any());
    }
}
