package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.Repo;
import com.bank.aird.enums.RepoType;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.service.repo.RepoService;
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
 *   <li><b>GITHUB 未接入的能力 fail-closed</b>：MR approve 回查、MR 状态、邮箱映射这些是放行判定依据，
 *       必须<b>明确失败</b>。返回「查不到」会被上层当成「没拦住」从而放行——那是安全漏洞，不是降级。</li>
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

    // ---------- 未接入能力必须明确拒绝 ----------

    @Test
    void githubRepoMrApprovalsIsRejectedNotFakedAsFalse() {
        Repo repo = createRepo("repo-gh-approvals", "GITHUB");

        BusinessException e = assertThrows(BusinessException.class,
                () -> syncService.getMrApprovals(repo.getId(), "1"));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("尚未支持"), "必须明说未支持：" + e.getMessage());
        assertTrue(e.getMessage().contains("GitHub"));
    }

    @Test
    void githubRepoVerifyMrApprovalIsRejectedNotReturnedAsNotApproved() {
        Repo repo = createRepo("repo-gh-verify-approval", "GITHUB");

        BusinessException e = assertThrows(BusinessException.class,
                () -> syncService.verifyMrApproval(repo.getId(), "1"));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("尚未支持"),
                "返回 approved=false 会被上层当成「确实没人审」，这是假信号；必须失败");
    }

    @Test
    void githubRepoMrStateIsRejected() {
        Repo repo = createRepo("repo-gh-mr-state", "GITHUB");

        BusinessException e = assertThrows(BusinessException.class,
                () -> syncService.getMrState(repo.getId(), "1"));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("尚未支持"));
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
