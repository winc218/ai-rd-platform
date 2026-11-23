package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.Repo;
import com.bank.aird.enums.RepoType;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 多托管平台路由：{@code repo.provider} 决定走 GitLab 还是 GitHub，而不是全局开关。
 *
 * <p>两条硬要求：</p>
 * <ol>
 *   <li><b>GITLAB 零回归</b>：provider 为空或为 GITLAB 的仓库，行为与引入 provider 之前完全一致。</li>
 *   <li><b>GITHUB 已接入的能力走真实回查</b>（A2：PR review approve / PR 状态 / 描述回填）；
 *       <b>仍未接入的 must fail-closed</b>（邮箱映射）：它同属放行判定依据，
 *       必须<b>明确失败</b>——返回「查不到」会被上层当成「没拦住」从而放行，那是安全漏洞，不是降级。</li>
 * </ol>
 */
@SpringBootTest
@Transactional
class GitLabSyncServiceProviderRoutingTest {

    @Autowired
    private GitLabSyncService syncService;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private GitHubApiClient gitHubApiClient;
    @Autowired
    private GitLabApiClient gitLabApiClient;

    private Repo createRepo(String key, String provider) {
        Repo repo = repoService.create(new RepoCreateRequest("仓库" + key, key,
                "https://github.com/winc218/" + key, provider == null ? null : "winc218/" + key,
                "main", "职责" + key, "Java17/SpringBoot3", RepoType.BACKEND, "TOKEN", null, null));
        repo.setProvider(provider);
        return repoRepository.save(repo);
    }

    @Test
    void newRepoDefaultsToGitLab() {
        Repo repo = repoService.create(new RepoCreateRequest("仓库默认", "repo-default-provider",
                "http://gitlab.intra/x/a.git", null, "main", "职责", "Java17",
                RepoType.BACKEND, "TOKEN", null, null));
        assertEquals("GITLAB", repo.getProvider(),
                "存量/新建仓库默认必须是 GITLAB，否则上线即改变全部现有仓库行为");
    }

    @Test
    void githubRepoRoutesCreateBranchToGitHubClient() {
        Repo repo = createRepo("repo-gh-branch", "GITHUB");
        int ghBefore = gitHubApiClient.callLog().size();
        int glBefore = gitLabApiClient.callLog().size();

        GitLabApiClient.BranchInfo info = syncService.createBranch(repo.getId(), "platform-selftest", "main");

        assertTrue(info.exists());
        assertTrue(gitHubApiClient.callLog().size() > ghBefore, "GITHUB 仓库必须走 GitHub 客户端");
        assertEquals(glBefore, gitLabApiClient.callLog().size(), "GITHUB 仓库不得触碰 GitLab 客户端");
    }

    @Test
    void gitlabRepoKeepsUsingGitLabClient() {
        Repo repo = createRepo("repo-gl-branch", "GITLAB");
        int ghBefore = gitHubApiClient.callLog().size();
        int glBefore = gitLabApiClient.callLog().size();

        GitLabApiClient.BranchInfo info = syncService.createBranch(repo.getId(), "feature/REQ-1", "main");

        assertTrue(info.exists());
        assertTrue(gitLabApiClient.callLog().size() > glBefore, "GITLAB 仓库必须仍走 GitLab 客户端");
        assertEquals(ghBefore, gitHubApiClient.callLog().size(), "GITLAB 仓库不得走 GitHub 客户端");
    }

    @Test
    void nullProviderBehavesLikeGitLab() {
        Repo repo = createRepo("repo-null-provider", null);
        int ghBefore = gitHubApiClient.callLog().size();
        int glBefore = gitLabApiClient.callLog().size();

        syncService.createBranch(repo.getId(), "feature/REQ-2", "main");

        assertTrue(gitLabApiClient.callLog().size() > glBefore, "provider 为空必须按 GITLAB 处理");
        assertEquals(ghBefore, gitHubApiClient.callLog().size());
    }

    @Test
    void githubRepoCommitFilesGoesThroughGitHubClient() {
        Repo repo = createRepo("repo-gh-commit", "GITHUB");
        syncService.createBranch(repo.getId(), "platform-selftest", "main");
        int ghBefore = gitHubApiClient.callLog().size();
        int glBefore = gitLabApiClient.callLog().size();

        var commit = syncService.commitFiles(repo.getId(), "platform-selftest",
                List.of(new com.bank.aird.infra.CommitPublisher.FileBlob("create", "A.java", "class A {}")),
                "feat: 一批文件", new com.bank.aird.infra.CommitPublisher.GitAuthor("张三", "z@bank.com"));

        assertNotNull(commit.sha());
        assertTrue(gitHubApiClient.callLog().size() > ghBefore);
        assertEquals(glBefore, gitLabApiClient.callLog().size(), "GITHUB 仓库提交不得落到 GitLab");
    }

    @Test
    void githubRepoMergeRequestGoesThroughGitHubClient() {
        Repo repo = createRepo("repo-gh-mr", "GITHUB");

        GitLabApiClient.MrInfo mr = syncService.createMergeRequest(repo.getId(), "platform-selftest",
                "main", "标题", "描述");

        assertTrue(mr.exists());
        assertNotNull(mr.iid());
    }

    // ---------- GitHub：A2 起 approve / 状态改为真实回查 ----------

    /**
     * 这三条用例<b>原来的断言是「GitHub 必须明确拒绝」</b>，A2 把它们反了过来：
     * 现在 GitHub 的 PR review、PR 状态、描述回填都走真实回查，拒绝才是缺陷
     * （GitHub 客户的 ⑥ 走不完）。
     *
     * <p>原来的那个<b>担心仍然成立</b>，只是换了个守卫位置：
     * 「查不了」绝不能伪装成「未 approve」——现在由 {@code GitHubPullReviewTest} 用真实 HTTP
     * 钉住（401/403 → 抛「凭据无权」、404 → 抛「PR 不存在」、5xx → 上抛），
     * 因此 mock 模式下返回的 {@code approved=false} 是一个<b>真结论</b>：
     * 要么确实没有 APPROVED review，要么最新一条是被要求修改。</p>
     */
    @Test
    @DisplayName("GitHub approve 回查：真的去查 review（有 APPROVED 就通过，不再是 400）")
    void githubRepoMrApprovalsIsQueried() {
        Repo repo = createRepo("repo-gh-approvals", "GITHUB");
        gitHubApiClient.simulateMockPull(ref(repo), "1", "open", "说明", null);
        gitHubApiClient.simulateMockReview(ref(repo), "1", "alice", "APPROVED", "2026-11-20T10:00:00Z");

        GitLabApiClient.ApprovalsInfo info = syncService.getMrApprovals(repo.getId(), "1");

        assertTrue(info.approved(), "GitHub 上有人 APPROVED 就该读到通过");
        assertEquals(List.of("alice"), info.approvedBy(), "归属核对要用这个名字");
    }

    @Test
    @DisplayName("GitHub approve 回查：没有 review 时返回「还没人评审」，不是「查不了」")
    void githubRepoVerifyMrApprovalReturnsARealAnswer() {
        Repo repo = createRepo("repo-gh-verify-approval", "GITHUB");

        GitLabSyncService.MrApprovalResult result = syncService.verifyMrApproval(repo.getId(), "1");

        assertTrue(result.supported(), "这次是真的查到了：PR 存在、review 列表为空");
        assertFalse(result.approved());
        assertEquals("review_required", result.stateRaw());
        assertNotNull(result.note(), "要解释「为什么不算通过」，否则上层只会看到 approved=false");
        assertTrue(result.note().contains("尚无有效的 APPROVED review"), result.note());
    }

    @Test
    @DisplayName("GitHub PR 状态：读得到 merged（绕过检测依赖它）")
    void githubRepoMrStateIsReadFromGitHub() {
        Repo repo = createRepo("repo-gh-mr-state", "GITHUB");
        gitHubApiClient.simulateMockPull(ref(repo), "1", "merged", "", null);

        assertEquals("merged", syncService.getMrState(repo.getId(), "1"));
    }

    /** 客户端用的仓库标识：有 projectId 时以它为准（与 {@code projectRef} 同一口径）。 */
    private String ref(Repo repo) {
        return repo.getProjectId() != null && !repo.getProjectId().isBlank()
                ? repo.getProjectId() : repo.getRepoKey();
    }

    @Test
    void githubRepoEmailMappingIsRejected() {
        Repo repo = createRepo("repo-gh-email", "GITHUB");

        BusinessException e = assertThrows(BusinessException.class,
                () -> syncService.isEmailRegistered("a@bank.com", repo.getId()));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("尚未支持"));
    }

    @Test
    void gitlabRepoApprovalsStillWorks() {
        Repo repo = createRepo("repo-gl-approvals", "GITLAB");

        GitLabApiClient.ApprovalsInfo info = syncService.getMrApprovals(repo.getId(), "1");

        assertNotNull(info, "GITLAB 路径必须零回归");
        var result = syncService.verifyMrApproval(repo.getId(), "1");
        assertTrue(result.supported());
    }

    // ---------- 凭据按平台取，不能串用 ----------

    @Test
    void githubRepoDoesNotBorrowGitLabToken() {
        Repo repo = createRepo("repo-gh-token", "GITHUB");
        // 未配 credentialRef、应用未配 github token → 必须为空串，绝不能回退去用 GitLab 的 token
        // （把 GitLab token 发到 api.github.com 既是凭据泄露也是必然 401）
        String ghToken = System.getenv("GITHUB_TOKEN");
        if (ghToken != null && !ghToken.isBlank()) {
            return; // 环境里真配了就别断言空
        }
        assertFalse(syncService.getBranch(repo.getId(), "main").exists(),
                "无凭据时 GitHub 分支应查不到（mock 模式下记录为不存在），不能假装存在");
    }
}
