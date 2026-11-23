package com.bank.aird.service.claim;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.GitHubConfig;
import com.bank.aird.entity.Repo;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.service.GitLabSyncService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.transaction.annotation.Transactional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 回填 PR 描述用的是<b>写路径凭据</b>（A2 判据⑤的最后半句）。
 *
 * <p><b>为什么必须单独验 token</b>：读路径与写路径的凭据在平台里是两条完全不同的链——
 * 读用 {@code RepoReadTokenResolver.resolve(repo, userId)}（可以带个人凭据），
 * 写用 {@code resolve(repo, null)}（只用仓库绑定/全局 Token）。回填是一次<b>写</b>。
 * 若这里误用了读路径的解析方式，私有仓库上会表现为「读得到、写不进去」，
 * 而错误信息只会说 403——排查方向会一路跑到权限配置上去。</p>
 *
 * <p>本类用 {@code @MockBean} 换掉客户端，只为了能<b>断言实参</b>：token 是字符串，
 * 真实客户端根本不会把它吐出来（也绝不该吐）。</p>
 */
@SpringBootTest
@Transactional
class GitHubBackfillTokenTest {

    private static final String PR = "9";

    @Autowired
    private GitLabSyncService gitLabSyncService;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private IdGenerator idGenerator;
    @Autowired
    private GitHubConfig gitHubConfig;

    @MockBean
    private GitHubApiClient gitHubApiClient;

    /** 原始全局 token：{@code GitHubConfig} 是单例 Bean，改完必须还原，否则污染同一上下文里的其它用例。 */
    private String originalToken;

    @org.junit.jupiter.api.BeforeEach
    void rememberToken() {
        originalToken = gitHubConfig.getToken();
    }

    @org.junit.jupiter.api.AfterEach
    void restoreToken() {
        gitHubConfig.setToken(originalToken);
    }

    private Repo githubRepo(String tag) {
        Repo repo = new Repo();
        repo.setId(idGenerator.nextId());
        repo.setProvider("GITHUB");
        repo.setName("回填凭据仓库" + repo.getId());
        repo.setRepoKey("winc218/token-" + tag + "-" + repo.getId());
        repo.setGitlabUrl("https://github.com/winc218/token-" + tag + ".git");
        repo.setResponsibility("回填凭据用例");
        // 不设 credentialRef：让它回落到「平台全局 Token」这一层——
        // 这正是写路径允许的最后一层，也是本用例要断言的那个值。
        return repoRepository.save(repo);
    }

    @Test
    @DisplayName("回填：读用读路径、写用写路径（全局 Token），且内容会变才 PATCH")
    void backfillUsesWritePathToken() {
        gitHubConfig.setToken("write-path-token");
        Repo repo = githubRepo("write");
        when(gitHubApiClient.getMergeRequestDescription(anyString(), anyString(), any()))
                .thenReturn("原有描述");

        gitLabSyncService.backfillReviewedBy(repo.getId(), PR, "张开发", "zhang@abc-bank.com");

        verify(gitHubApiClient).updateMergeRequestDescription(
                eq(repo.getRepoKey()), eq(PR),
                contains("Reviewed-by: 张开发 <zhang@abc-bank.com>"),
                eq("write-path-token"));
    }

    @Test
    @DisplayName("回填：描述里已有同一 trailer → 一次 PATCH 都不发")
    void noPatchWhenNothingChanges() {
        gitHubConfig.setToken("write-path-token");
        Repo repo = githubRepo("noop");
        when(gitHubApiClient.getMergeRequestDescription(anyString(), anyString(), any()))
                .thenReturn("原有描述\n\n## 认领\nReviewed-by: 张开发 <zhang@abc-bank.com>\n");

        gitLabSyncService.backfillReviewedBy(repo.getId(), PR, "张开发", "zhang@abc-bank.com");

        verify(gitHubApiClient, never())
                .updateMergeRequestDescription(anyString(), anyString(), anyString(), anyString());
    }
}
