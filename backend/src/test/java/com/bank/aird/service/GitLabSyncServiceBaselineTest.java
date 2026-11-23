package com.bank.aird.service;

import com.bank.aird.config.GitLabConfig;
import com.bank.aird.entity.Repo;
import com.bank.aird.infra.CommitPublisher;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.identity.RepoReadTokenResolver;
import com.bank.aird.service.repo.RepoIndexService;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 回查的<b>基线语义</b>（V37）：判「这条分支相对基线有没有交付」，不是「这个 commit 改了哪些文件」。
 *
 * <p><b>病</b>：改前 {@code passed = branchExists && commitExists && 该 commit 的 diff 数 > 0}，
 * 于是<b>在默认分支上随便一个提交也能通过回查</b>——它证明的是「这个 commit 改了 6 个文件」，
 * 不是「这条分支有交付内容」。文案还写成「与基线无文件差异」，把「相对基线没差异」与
 * 「未记录基线、只看了一个提交」混成一句。</p>
 *
 * <p><b>本类只测判定与措辞</b>（mock 客户端）；compare 端点怎么拉、怎么分页、失败怎么变未知，
 * 由 {@code GitLabApiClientCompareTest} 用真 HTTP 端点钉住；任务创建时怎么记基线由
 * {@code BaselineRecordedOnTaskTest} 钉住。</p>
 */
class GitLabSyncServiceBaselineTest {

    private static final long REPO_ID = 7201L;
    private static final long USER_ID = 3201L;
    private static final String PROJECT = "order-backend";
    private static final String BASE_REF = "main";
    private static final String BASE_SHA = "aaaa1111bbbb2222cccc3333dddd4444eeee5555";
    private static final String FEATURE = "feature/REQ-B2-1";
    private static final String HEAD_SHA = "0f5d9e9c703c4b3d8f3b0c1a2d4e5f60718293a4";
    private static final String PAT = "glpat-personal-8888";

    private final GitLabApiClient gitLabApiClient = mock(GitLabApiClient.class);
    private final RepoService repoService = mock(RepoService.class);
    private final RepoReadTokenResolver tokenResolver = mock(RepoReadTokenResolver.class);
    private final GitLabSyncService syncService = new GitLabSyncService(
            gitLabApiClient, mock(GitHubApiClient.class), mock(CommitPublisher.class), repoService,
            mock(RepoIndexService.class), mock(UserRepository.class), mock(RepoRepository.class),
            new GitLabConfig(), tokenResolver);

    @BeforeEach
    void setUp() {
        Repo repo = new Repo();
        repo.setId(REPO_ID);
        repo.setRepoKey(PROJECT);
        repo.setProvider("GITLAB");
        repo.setDefaultBranch(BASE_REF);
        when(repoService.getOrThrow(REPO_ID)).thenReturn(repo);
        when(tokenResolver.resolve(any(), any()))
                .thenReturn(new RepoReadTokenResolver.ResolvedToken(PAT,
                        RepoReadTokenResolver.Source.USER_CREDENTIAL));
        when(gitLabApiClient.getBranch(PROJECT, FEATURE, PAT))
                .thenReturn(new GitLabApiClient.BranchInfo(true, FEATURE, HEAD_SHA));
        // 分支上的 commit 本身是健康的（有 diff 数据），用来证明「结论由基线决定，不由它决定」
        when(gitLabApiClient.getCommit(PROJECT, HEAD_SHA, PAT)).thenReturn(
                new GitLabApiClient.CommitInfo(true, HEAD_SHA, "winc218", "winc218@users.noreply.github.com",
                        "winc218", "winc218@users.noreply.github.com", "feat: x", 6, List.of()));
    }

    private GitLabSyncService.VerifyResult verifyWithBase() {
        return syncService.verifyBranchAndCommit(REPO_ID, FEATURE, null, null, USER_ID,
                BASE_SHA, BASE_REF);
    }

    // ---------- 判据 1：分支 head 就是基线 → 不通过 ----------

    @Test
    @DisplayName("判据1 分支与基线没有差异 → 不通过，reason 含「没有差异」且含基线 ref")
    void branchAtBaseIsRejected() {
        // 这就是改前会「通过」的那个场景：直接在默认分支上回查（head == 基线）
        when(gitLabApiClient.compare(PROJECT, BASE_SHA, HEAD_SHA, PAT))
                .thenReturn(new GitLabApiClient.CompareInfo(List.of(), null, BASE_SHA, HEAD_SHA));

        GitLabSyncService.VerifyResult r = verifyWithBase();

        assertFalse(r.passed(), "分支就是基线本身：没有任何交付内容，不许放行");
        assertTrue(r.reason().contains("没有差异"), "要说清是「没有差异」：" + r.reason());
        assertTrue(r.reason().contains(BASE_REF), "要写出基线 ref（用户才知道是跟谁比）：" + r.reason());
        assertTrue(r.reason().contains("分支就是基线本身"),
                "还要点出最可能的原因，别让人以为是工具坏了：" + r.reason());
        assertTrue(r.comparedWithBase(), "这一位要标明结论是按基线比较得出的");
    }

    // ---------- 判据 2：相对基线有 3 个文件差异 → 通过 ----------

    @Test
    @DisplayName("判据2 相对基线有 3 个文件差异 → 通过，reason 含基线 ref、short sha 与 3")
    void branchWithDeliveryPasses() {
        when(gitLabApiClient.compare(PROJECT, BASE_SHA, HEAD_SHA, PAT))
                .thenReturn(new GitLabApiClient.CompareInfo(
                        List.of("a/A.java", "b/B.java", "c/C.java"), null, BASE_SHA, HEAD_SHA));

        GitLabSyncService.VerifyResult r = verifyWithBase();

        assertTrue(r.passed(), "相对基线有交付 → 通过：" + r.reason());
        assertTrue(r.reason().contains(BASE_REF), "要写出基线 ref：" + r.reason());
        assertTrue(r.reason().contains(BASE_SHA.substring(0, 7)), "要写出 short sha：" + r.reason());
        assertTrue(r.reason().contains("3"), "要写出文件数：" + r.reason());
        assertTrue(r.diffSummary().contains("相对基线"),
                "diffSummary 也要带口径，别让人以为数的是单个提交：" + r.diffSummary());
    }

    // ---------- 判据 3：compare 失败 → 未知，不是「没有差异」 ----------

    @Test
    @DisplayName("判据3 compare 上游 500 → 不通过，reason 含「无法读取与基线的差异」，不含「无文件差异」")
    void compareFailureIsUnknownNotZero() {
        when(gitLabApiClient.compare(PROJECT, BASE_SHA, HEAD_SHA, PAT))
                .thenReturn(GitLabApiClient.CompareInfo.unknown(BASE_SHA, HEAD_SHA,
                        "上游返回 500"));

        GitLabSyncService.VerifyResult r = verifyWithBase();

        assertFalse(r.passed(), "读不出来不许当通过");
        assertTrue(r.reason().contains("无法读取与基线的差异"),
                "要说清是「我们没读到」：" + r.reason());
        assertTrue(r.reason().contains("500"), "上游原因要带出来：" + r.reason());
        assertFalse(r.reason().contains("无文件差异"),
                "把「读不到」写成「没有差异」，用户会去查自己的分支：" + r.reason());
        assertFalse(r.reason().contains("没有差异"), "同上：" + r.reason());
        assertTrue(r.diffSummary().contains("未知"), "diffSummary 要标未知：" + r.diffSummary());
    }

    // ---------- 判据 4：未记录基线 → 退化，但必须自报口径 ----------

    @Test
    @DisplayName("判据4 老任务没有 base_sha → 按提交变更数判定，reason 必须含「未记录基线」")
    void withoutBaseFallsBackAndSaysSo() {
        // 5 参重载 = 没有基线（老任务 / 创建时取基线失败）
        GitLabSyncService.VerifyResult r = syncService.verifyBranchAndCommit(
                REPO_ID, FEATURE, null, null, USER_ID);

        assertTrue(r.passed(), "退化路径下「该提交有 6 个文件变更」仍可按旧口径通过");
        assertTrue(r.reason().contains("未记录基线"),
                "退化必须自报口径，不能读起来像比较过基线：" + r.reason());
        assertTrue(r.reason().contains("变更文件数"), "要说清退化后判的是什么：" + r.reason());
        assertFalse(r.comparedWithBase(), "这一位必须是 false");
        assertNull(r.baseSha(), "没有基线就不许凭空给一个");
    }

    // ---------- 判据 5：既有三种区分不被破坏 ----------

    @Test
    @DisplayName("判据5a 分支不存在 → 「分支不存在：<分支>」（带基线时也一样）")
    void branchMissingStillReportedAsMissing() {
        when(gitLabApiClient.getBranch(PROJECT, FEATURE, PAT))
                .thenReturn(new GitLabApiClient.BranchInfo(false, FEATURE, null));

        GitLabSyncService.VerifyResult r = verifyWithBase();

        assertFalse(r.passed());
        assertTrue(r.reason().contains("分支不存在：" + FEATURE),
                "分支不存在与「没有差异」是两件事：" + r.reason());
    }

    @Test
    @DisplayName("判据5b commit 不存在 → 「分支 HEAD commit 不存在」（不去比基线）")
    void commitMissingStillReportedAsMissing() {
        when(gitLabApiClient.getCommit(PROJECT, HEAD_SHA, PAT)).thenReturn(
                new GitLabApiClient.CommitInfo(false, HEAD_SHA, null, null, null, null,
                        null, 0, List.of()));

        GitLabSyncService.VerifyResult r = verifyWithBase();

        assertFalse(r.passed());
        assertTrue(r.reason().contains("commit 不存在"), "要区分「commit 不存在」：" + r.reason());
        assertFalse(r.reason().contains("没有差异"), "commit 都没有，谈不上差异：" + r.reason());
    }

    @Test
    @DisplayName("判据5c 无可用凭据且读不到分支 → 仍是「无法读取该仓库」，不下「不存在」的结论")
    void unreadableRepoStillNotReportedAsMissingBranch() {
        when(tokenResolver.resolve(any(), any()))
                .thenReturn(new RepoReadTokenResolver.ResolvedToken("",
                        RepoReadTokenResolver.Source.NONE));
        when(gitLabApiClient.getBranch(PROJECT, FEATURE, ""))
                .thenReturn(new GitLabApiClient.BranchInfo(false, FEATURE, null));

        GitLabSyncService.VerifyResult r = verifyWithBase();

        assertFalse(r.passed());
        assertTrue(r.reason().contains("无法读取该仓库"), "匿名读私有库必然 404，不能判「分支不存在」：" + r.reason());
        assertFalse(r.reason().contains("分支不存在"), "同上：" + r.reason());
    }

    /** 元断言：上面几条「没有差异」的否定断言要真能抓住旧文案。 */
    @Test
    @DisplayName("元断言：旧文案「与基线无文件差异」确实会被 contains 命中")
    void metaOldWordingWouldBeCaught() {
        assertTrue("与基线无文件差异（变更文件数为 0）".contains("无文件差异"),
                "子串检查失效");
        assertTrue(!("相对基线 main@aaaa111 变更 3 个文件".contains("无文件差异")),
                "新文案不该被误判");
    }
}
