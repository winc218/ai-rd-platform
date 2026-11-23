package com.bank.aird.service;

import com.bank.aird.config.GitLabConfig;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.User;
import com.bank.aird.infra.CommitPublisher;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.infra.UpstreamHttpException;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.identity.RepoReadTokenResolver;
import com.bank.aird.service.repo.RepoIndexService;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 回查（模式B 放行依据）的<b>凭据语义</b>：读不到仓库 ≠ 分支不存在。
 *
 * <p><b>缺陷（8081 实测）</b>：{@code verifyBranchAndCommit} 没有 userId，读分支/commit 走
 * {@code resolveToken(repo)}（只认仓库绑定与全局 Token），于是<b>回查是匿名请求</b>。
 * 私有仓库匿名读必然 404，被翻译成「分支不存在：main」。同一个分支，代码索引（传了 userId、
 * 用了个人 PAT）读得到，回查却说不存在——两件事在界面上长得一模一样，用户会去改分支名，
 * 改到天亮也没用。</p>
 *
 * <p><b>三种失败必须分开</b>（本类按这三种各钉一条）：</p>
 * <ol>
 *   <li>没带任何凭据 + 404 → 「无法读取该仓库…未提供可用凭据」，<b>不含</b>「分支不存在」；</li>
 *   <li>带了凭据 + 404 → 才是「分支不存在」；</li>
 *   <li>401/403 → 「凭据无权访问该仓库（HTTP 40x）」，同样不许说成分支不存在。</li>
 * </ol>
 *
 * <p>全部用 mock 客户端，<b>不联网</b>。上游 5xx/网络异常那一路仍照旧上抛——把「服务不可用」
 * 伪装成一条回查结论，等于把宕机写进审计。</p>
 */
class GitLabSyncServiceVerifyAuthzTest {

    private static final long REPO_ID = 7001L;
    private static final long USER_ID = 3001L;
    private static final long LEADER_ID = 4001L;
    private static final String PROJECT_REF = "order-backend";
    private static final String BRANCH = "main";
    /** 与 8081 实测的索引 commit 同形态（真实 sha，不是 HEAD）。 */
    private static final String SHA = "0f5d9e9c703c4b3d8f3b0c1a2d4e5f60718293a4";
    private static final String PAT = "glpat-personal-7777";

    private final GitLabApiClient gitLabApiClient = mock(GitLabApiClient.class);
    private final GitHubApiClient gitHubApiClient = mock(GitHubApiClient.class);
    private final RepoService repoService = mock(RepoService.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final RepoReadTokenResolver tokenResolver = mock(RepoReadTokenResolver.class);
    private final GitLabSyncService syncService = new GitLabSyncService(
            gitLabApiClient, gitHubApiClient, mock(CommitPublisher.class), repoService,
            mock(RepoIndexService.class), userRepository, mock(RepoRepository.class),
            new GitLabConfig(), tokenResolver);

    private final Repo repo = new Repo();

    @BeforeEach
    void setUp() {
        repo.setId(REPO_ID);
        repo.setRepoKey(PROJECT_REF);
        repo.setProvider("GITLAB");
        repo.setDefaultBranch(BRANCH);
        when(repoService.getOrThrow(REPO_ID)).thenReturn(repo);
    }

    private void credential(RepoReadTokenResolver.Source source, String token) {
        when(tokenResolver.resolve(repo, USER_ID))
                .thenReturn(new RepoReadTokenResolver.ResolvedToken(token, source));
    }

    private void branchExists(String sha) {
        when(gitLabApiClient.getBranch(PROJECT_REF, BRANCH, PAT))
                .thenReturn(new GitLabApiClient.BranchInfo(true, BRANCH, sha));
    }

    private void commit(String sha, String authorEmail, int changedFiles) {
        when(gitLabApiClient.getCommit(PROJECT_REF, sha, PAT)).thenReturn(
                new GitLabApiClient.CommitInfo(true, sha, "张开发", authorEmail, "张开发", authorEmail,
                        "feat: 生成", changedFiles, List.of("A.java")));
    }

    // ---------- 判据 1：有个人凭据 + 分支存在 → 读得到真实 sha ----------

    @Test
    @DisplayName("带上操作人凭据后，私有仓库的分支与 commit 都读得到（headCommit 是真实 sha）")
    void withPersonalCredentialReadsBranchAndCommit() {
        credential(RepoReadTokenResolver.Source.USER_CREDENTIAL, PAT);
        branchExists(SHA);
        commit(SHA, "zhang@bank.com", 2);

        GitLabSyncService.VerifyResult r = syncService.verifyBranchAndCommit(
                REPO_ID, BRANCH, null, null, USER_ID);

        assertTrue(r.branchExists(), "有凭据时必须读得到分支");
        assertEquals(SHA, r.headCommit(), "headCommit 必须是分支真实 sha（可与索引的 commit 对照）");
        assertTrue(r.commitExists());
        assertTrue(r.passed(), "分支 + commit + 非空 diff → passed=true");
        // 精确断言「用的是个人 PAT」：传 null 就是本轮修的那个缺陷
        verify(gitLabApiClient).getBranch(PROJECT_REF, BRANCH, PAT);
        verify(gitLabApiClient).getCommit(PROJECT_REF, SHA, PAT);
    }

    // ---------- 判据 2：没凭据 + 404 → 不许说「分支不存在」 ----------

    @Test
    @DisplayName("没有任何凭据时读出 404：必须说「读不到/缺凭据」，不许断言分支不存在")
    void missingCredentialNeverClaimsBranchMissing() {
        credential(RepoReadTokenResolver.Source.NONE, "");
        when(gitLabApiClient.getBranch(PROJECT_REF, BRANCH, "")).thenReturn(
                new GitLabApiClient.BranchInfo(false, BRANCH, null));

        GitLabSyncService.VerifyResult r = syncService.verifyBranchAndCommit(
                REPO_ID, BRANCH, null, null, USER_ID);

        assertFalse(r.passed());
        assertFalse(r.branchExists(), "读不到就是读不到，不能报成「查过、不存在」");
        assertTrue(r.reason().contains("凭据"),
                "必须把排查方向指向凭据：" + r.reason());
        assertFalse(r.reason().contains("分支不存在"),
                "匿名 404 是最常见的「没权限」，把它写成事实会把用户引去改分支名：" + r.reason());
        assertEquals("未读取（无法访问仓库）", r.diffSummary(),
                "diffSummary 也要标明「没读到」，不能写成「变更文件数：0」（那读起来像查过）");
    }

    // ---------- 判据 3：有凭据 + 404 → 这才叫分支不存在 ----------

    @Test
    @DisplayName("带着凭据仍 404：这时才是真的分支不存在")
    void withCredential404MeansBranchReallyMissing() {
        credential(RepoReadTokenResolver.Source.USER_CREDENTIAL, PAT);
        when(gitLabApiClient.getBranch(PROJECT_REF, "feature/not-there", PAT)).thenReturn(
                new GitLabApiClient.BranchInfo(false, "feature/not-there", null));

        GitLabSyncService.VerifyResult r = syncService.verifyBranchAndCommit(
                REPO_ID, "feature/not-there", null, null, USER_ID);

        assertTrue(r.reason().contains("分支不存在"),
                "有凭据时 404 才是事实结论：" + r.reason());
        assertFalse(r.passed());
    }

    // ---------- 判据 4：401/403 → 凭据无权，而不是「不存在」 ----------

    @Test
    @DisplayName("上游 403：报文要说「凭据无权访问（HTTP 403）」，不许混成分支不存在")
    void forbiddenIsReportedAsAuthorizationFailure() {
        credential(RepoReadTokenResolver.Source.USER_CREDENTIAL, PAT);
        when(gitLabApiClient.getBranch(PROJECT_REF, BRANCH, PAT)).thenThrow(
                new UpstreamHttpException(400, 403,
                        "GitLab 调用失败：GET /projects/x/repository/branches/main → 上游返回 403"));

        GitLabSyncService.VerifyResult r = syncService.verifyBranchAndCommit(
                REPO_ID, BRANCH, null, null, USER_ID);

        assertFalse(r.passed());
        assertTrue(r.reason().contains("凭据") && r.reason().contains("403"),
                "要保留上游状态码，且指向凭据：" + r.reason());
        assertFalse(r.reason().contains("不存在"),
                "无权访问被写成「不存在」，是这条链路最容易误导人的地方：" + r.reason());
        // 分支状态未知 → 不落地「读到了但为空」这种假事实
        assertEquals(null, r.headCommit(), "连分支都没读到，headCommit 只能是 null");
    }

    // ---------- 判据 5：author 与牵头人不一致 → identityMatched=false ----------

    @Test
    @DisplayName("作者与牵头人 gitEmail 不一致：identityMatched=false 且原因非空")
    void identityMismatchIsReported() {
        credential(RepoReadTokenResolver.Source.USER_CREDENTIAL, PAT);
        branchExists(SHA);
        commit(SHA, "someone-else@bank.com", 1);
        User leader = new User();
        leader.setId(LEADER_ID);
        leader.setGitEmail("zhang@bank.com");
        when(userRepository.findById(LEADER_ID)).thenReturn(Optional.of(leader));

        GitLabSyncService.VerifyResult r = syncService.verifyBranchAndCommit(
                REPO_ID, BRANCH, null, LEADER_ID, USER_ID);

        assertEquals(Boolean.FALSE, r.identityMatched(), "作者邮箱与牵头人不一致 → 明确 false");
        assertNotNull(r.identityMismatchReason(), "不一致必须写清「实际 / 应为」");
        assertTrue(r.identityMismatchReason().contains("someone-else@bank.com")
                        && r.identityMismatchReason().contains("zhang@bank.com"),
                "原因里要能直接看出两边各是什么：" + r.identityMismatchReason());
    }

    // ---------- 附加：上游 5xx 不许伪装成回查结论 ----------

    @Test
    @DisplayName("上游 5xx 仍然上抛：把服务不可用写成一条回查结论，等于把宕机写进审计")
    void upstreamServerErrorIsRethrown() {
        credential(RepoReadTokenResolver.Source.USER_CREDENTIAL, PAT);
        when(gitLabApiClient.getBranch(PROJECT_REF, BRANCH, PAT)).thenThrow(
                new UpstreamHttpException(503, 500, "GitLab 调用失败：上游返回 500"));

        assertThrows(UpstreamHttpException.class, () -> syncService.verifyBranchAndCommit(
                REPO_ID, BRANCH, null, null, USER_ID));
    }
}
