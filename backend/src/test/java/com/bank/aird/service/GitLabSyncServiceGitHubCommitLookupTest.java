package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.User;
import com.bank.aird.enums.RepoType;
import com.bank.aird.infra.CommitPublisher;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模式B（本地 push → 平台回查放行）在 <b>GitHub</b> 仓库上的回查链路。
 *
 * <p><b>修的洞</b>：{@code GitLabSyncService.getCommit} 原在 {@code isGitHub(repo)} 时直接返回
 * {@code new CommitInfo(false, sha, null, ...)}（注释：「GitHub 的 commit 查询尚未接入」）。
 * 于是 {@code verifyBranchAndCommit} 的 {@code passed = branchExists && commitExists && changedCount > 0}
 * 里 {@code commitExists} 恒为 false → <b>GitHub 仓库上回查恒不通过</b>，只阻断、不误放。</p>
 *
 * <p>fail-closed 本身是对的，代价是这条功能在 GitHub 上等于不存在。本类要钉住四件事：</p>
 * <ol>
 *   <li>GitHub 仓库回查走 GitHub 客户端，<b>不触碰</b> GitLab 客户端；</li>
 *   <li>能真正查到 commit 并解析出 author/email/文件数，{@code passed} 可以为真；</li>
 *   <li>查不到（404）仍落 {@code passed=false}——<b>不为了「让链路走通」把 exists 默认成 true</b>；</li>
 *   <li>GitLab 仓库零回归。</li>
 * </ol>
 */
@SpringBootTest
@Transactional
class GitLabSyncServiceGitHubCommitLookupTest {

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
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;

    private Repo createRepo(String key, String provider) {
        Repo repo = repoService.create(new RepoCreateRequest("仓库" + key, key,
                "https://github.com/winc218/" + key, provider == null ? null : "winc218/" + key,
                "main", "职责" + key, "Java17/SpringBoot3", RepoType.BACKEND, "TOKEN", null, null));
        repo.setProvider(provider);
        return repoRepository.save(repo);
    }

    /**
     * 与 {@code GitLabSyncService.projectRef} 同口径：优先 {@code projectId}，为空才用 {@code repoKey}。
     *
     * <p>测试里若直接拿 {@code repoKey} 播种、而服务端按 {@code projectId} 查，两边键不一致，
     * 会得到「刚提交的 commit 查不到」这种假缺陷——这个坑必须先对齐再断言。</p>
     */
    private String projectRefOf(Repo repo) {
        return repo.getProjectId() != null && !repo.getProjectId().isBlank()
                ? repo.getProjectId() : repo.getRepoKey();
    }

    /** 建一个 GitHub 仓库 + 一个分支 + 一次提交，返回该 commit 的 sha。 */
    private String seedGitHubCommit(String key, String branchName, String authorName, String authorEmail) {
        Repo repo = createRepo(key, "GITHUB");
        String ref = "main";
        gitHubApiClient.createBranch(projectRefOf(repo), branchName, ref, null);
        CommitPublisher.CommitResult commit = gitHubApiClient.commitFiles(projectRefOf(repo), branchName,
                "feat: 生成", java.util.List.of(
                        new CommitPublisher.FileBlob("create", "src/main/java/A.java", "class A {}")),
                new CommitPublisher.GitAuthor(authorName, authorEmail), null);
        assertNotNull(commit.sha());
        return commit.sha();
    }

    @Test
    void githubCommitLookupUsesGitHubClientAndFindsTheCommit() {
        String sha = seedGitHubCommit("gh-lookup", "feature/REQ-1", "张开发", "zhang@bank.com");
        Repo repo = repoRepository.findByRepoKey("gh-lookup").orElseThrow();

        int ghBefore = gitHubApiClient.callLog().size();
        int glBefore = gitLabApiClient.callLog().size();

        GitLabApiClient.CommitInfo info = syncService.getCommit(repo.getId(), sha);

        assertTrue(info.exists(), "GitHub 仓库必须能查到 commit——否则模式B 在 GitHub 上永远阻断");
        assertEquals(sha, info.sha());
        assertEquals("张开发", info.authorName());
        assertEquals("zhang@bank.com", info.authorEmail());
        assertEquals(1, info.changedFileCount());
        assertTrue(gitHubApiClient.callLog().size() > ghBefore, "GitHub 仓库必须走 GitHub 客户端");
        assertEquals(glBefore, gitLabApiClient.callLog().size(), "GitHub 仓库不得触碰 GitLab 客户端");
    }

    @Test
    void githubVerifyPassesWhenBranchAndCommitExist() {
        String sha = seedGitHubCommit("gh-verify", "feature/REQ-2", "张开发", "zhang@bank.com");
        Repo repo = repoRepository.findByRepoKey("gh-verify").orElseThrow();
        User leader = leader("zhang@bank.com");

        GitLabSyncService.VerifyResult result = syncService.verifyBranchAndCommit(
                repo.getId(), "feature/REQ-2", sha, leader.getId(), null);

        assertTrue(result.passed(),
                "分支存在 + commit 存在 + 非空 diff → 必须 passed=true（修复前 GitHub 上恒 false）");
        assertEquals(Boolean.TRUE, result.identityMatched(),
                "author 与牵头人 gitEmail 一致 → identityMatched=true");
    }

    @Test
    void githubVerifyStillFailsClosedWhenCommitDoesNotExist() {
        seedGitHubCommit("gh-missing", "feature/REQ-3", "张开发", "zhang@bank.com");
        Repo repo = repoRepository.findByRepoKey("gh-missing").orElseThrow();
        User leader = leader("zhang@bank.com");

        // 分支存在，但这个 sha 从未提交过
        GitLabSyncService.VerifyResult result = syncService.verifyBranchAndCommit(
                repo.getId(), "feature/REQ-3", "0000000000000000000000000000000000000000", leader.getId(), null);

        assertFalse(result.passed(),
                "commit 查不到必须 passed=false——不许为了让链路「能走通」把 exists 默认成 true");
        assertNull(result.identityMatched(), "没通过就不做身份判定");
    }

    @Test
    void githubVerifyStillFailsClosedWhenBranchDoesNotExist() {
        Repo repo = createRepo("gh-nobranch", "GITHUB");
        User leader = leader("zhang@bank.com");

        GitLabSyncService.VerifyResult result = syncService.verifyBranchAndCommit(
                repo.getId(), "feature/never-created", null, leader.getId(), null);

        assertFalse(result.passed(), "分支不存在必须阻断，行为与修复前一致");
    }

    @Test
    void gitlabRepoKeepsUsingGitLabClientForCommitLookup() {
        Repo repo = repoService.create(new RepoCreateRequest("仓库GL", "gl-lookup",
                "http://gitlab.intra/x/a.git", null, "main", "职责", "Java17",
                RepoType.BACKEND, "TOKEN", null, null));
        gitLabApiClient.createBranch(projectRefOf(repo), "feature/REQ-4", "main", null);
        CommitPublisher.CommitResult commit = gitLabApiClient.commitFiles(projectRefOf(repo), "feature/REQ-4",
                "feat: 生成", java.util.List.of(
                        new CommitPublisher.FileBlob("create", "src/A.java", "class A {}")),
                new CommitPublisher.GitAuthor("张开发", "zhang@bank.com"), null);

        int ghBefore = gitHubApiClient.callLog().size();
        int glBefore = gitLabApiClient.callLog().size();

        GitLabApiClient.CommitInfo info = syncService.getCommit(repo.getId(), commit.sha());

        assertTrue(info.exists(), "GitLab 仓库零回归");
        assertEquals("张开发", info.authorName());
        assertTrue(gitLabApiClient.callLog().size() > glBefore, "GitLab 仓库仍走 GitLab 客户端");
        assertEquals(ghBefore, gitHubApiClient.callLog().size(), "GitLab 仓库不得走 GitHub 客户端");
    }

    /**
     * 取演示账号 dev 并设好 gitEmail 作为牵头人。
     *
     * <p>本类是 {@code @Transactional} 测试，改库会在用例结束后回滚，不会污染其它用例的 dev 记录。</p>
     */
    private User leader(String gitEmail) {
        User u = userRepository.findByUsername("dev").orElseThrow();
        u.setGitEmail(gitEmail);
        u.setGitName("张开发");
        return userRepository.save(u);
    }
}
