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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 回查里<b>「变更文件数读不出来」与「确实没有变更」必须分开</b>。
 *
 * <p>这两件事原来在界面上是同一句话（「与基线无文件差异」），用户会去查自己的分支，
 * 而实际上是我们没取到。前者是<b>未知</b>（不许当成没差异，也就不许 passed），
 * 后者是<b>事实结论</b>（确实 0 个文件，回查不通过是正常的）。</p>
 *
 * <p>本类只测这一层的<b>措辞与判定</b>（mock 客户端）；「/diff 端点怎么拉、怎么分页、
 * 失败怎么变未知」由 {@code GitLabApiClientCommitDiffTest} 用真 HTTP 端点钉住。</p>
 */
class GitLabSyncServiceDiffUnknownTest {

    private static final long REPO_ID = 7101L;
    private static final long USER_ID = 3101L;
    private static final String PROJECT = "order-backend";
    private static final String BRANCH = "main";
    private static final String SHA = "0f5d9e9c703c4b3d8f3b0c1a2d4e5f60718293a4";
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
        repo.setDefaultBranch(BRANCH);
        when(repoService.getOrThrow(REPO_ID)).thenReturn(repo);
        when(tokenResolver.resolve(repo, USER_ID))
                .thenReturn(new RepoReadTokenResolver.ResolvedToken(PAT,
                        RepoReadTokenResolver.Source.USER_CREDENTIAL));
        when(gitLabApiClient.getBranch(PROJECT, BRANCH, PAT))
                .thenReturn(new GitLabApiClient.BranchInfo(true, BRANCH, SHA));
    }

    private void commitWith(Integer changedFileCount, String diffError) {
        when(gitLabApiClient.getCommit(PROJECT, SHA, PAT)).thenReturn(
                new GitLabApiClient.CommitInfo(true, SHA, "winc218", "winc218@users.noreply.github.com",
                        "winc218", "winc218@users.noreply.github.com", "init", changedFileCount,
                        List.of(), List.of(), diffError));
    }

    @Test
    @DisplayName("变更文件数未知：reason 必须写「无法读取变更文件」，不许写「与基线无文件差异」")
    void unknownChangedCountIsNotReportedAsNoDiff() {
        commitWith(null, "GitLab 调用失败：GET /projects/x/repository/commits/y/diff → 上游返回 500");

        GitLabSyncService.VerifyResult r = syncService.verifyBranchAndCommit(
                REPO_ID, BRANCH, null, null, USER_ID);

        assertFalse(r.passed(), "未知不许当通过");
        assertTrue(r.reason().contains("无法读取变更文件"),
                "要说清是「我们没读到」：" + r.reason());
        assertTrue(r.reason().contains("500"), "上游原因要带出来，便于判断是权限还是故障：" + r.reason());
        assertFalse(r.reason().contains("与基线无文件差异"),
                "把「读不到」说成「确实没差异」，用户会去查自己的分支：" + r.reason());
        assertTrue(r.diffSummary().contains("未知"),
                "diffSummary 也要标明未知，不能是「变更文件数：0」：" + r.diffSummary());
        assertNull(r.identityMatched(), "没通过就不做身份判定（与既有 fail-closed 口径一致）");
    }

    @Test
    @DisplayName("diff 明确为空：这是事实结论；但这条路径「未记录基线」，必须写明口径")
    void trulyEmptyDiffIsReportedAsNoDiff() {
        commitWith(0, null);

        GitLabSyncService.VerifyResult r = syncService.verifyBranchAndCommit(
                REPO_ID, BRANCH, null, null, USER_ID);

        assertFalse(r.passed());
        // v1.5 改文案：这条用例走的是**未记录基线**的退化路径（5 参重载不传 baseSha），
        // 判的是「这个提交有没有改文件」。原来的「与基线无文件差异」把两种情形混成一句：
        // 「相对基线比较过、没差异」和「没记基线、只看了一个提交」。两者含义不同，
        // 在默认分支上后者恒为「有差异」→ 会放行一条其实什么都没交付的分支（正是 B2 要治的病）。
        assertTrue(r.reason().contains("未记录基线"),
                "退化路径必须自报口径，否则读的人会以为比较过基线：" + r.reason());
        assertTrue(r.reason().contains("没有文件变更"), "空数组仍是事实结论：" + r.reason());
        assertTrue(r.diffSummary().startsWith("变更文件数：0（未记录基线，按提交 "),
                "diffSummary 要带上「用的哪把尺子」：" + r.diffSummary());
        assertFalse(r.comparedWithBase(), "5 参重载没有基线，这一位必须是 false");
    }

    @Test
    @DisplayName("有变更时 author 一致性校验才会真的执行（这是「恒 null」被修好的证据）")
    void identityCheckRunsOnceDiffIsReadable() {
        commitWith(3, null);

        GitLabSyncService.VerifyResult r = syncService.verifyBranchAndCommit(
                REPO_ID, BRANCH, null, null, USER_ID);

        // leaderId 为空 → 仍 fail-closed（null），但**原因**必须是「牵头人未解析」，
        // 而不是「压根没走到校验」。这一步区分了「没执行」与「执行了但无法判定」。
        assertTrue(r.passed(), "分支 + commit + 3 个文件 → passed=true");
        assertNull(r.identityMatched());
        assertTrue(r.identityMismatchReason() != null
                        && r.identityMismatchReason().contains("牵头人未解析"),
                "走到校验但无法判定，原因要写清：" + r.identityMismatchReason());
    }
}
