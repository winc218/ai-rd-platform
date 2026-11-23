package com.bank.aird.service.claim;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Repo;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.service.GitLabSyncService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GitHub 仓库上的模式B 认领回查（A2）：<b>从"明确拒绝"变成"能回查"</b>。
 *
 * <p><b>改前是什么样</b>：{@code GitLabSyncService} 对 approve 回查 / MR 状态 / 描述回填四处都用
 * {@code requireGitLab(repo, ...)} 直接抛 400「尚未支持 GitHub」——GitHub 客户的 ⑥ 走不完。
 * 那不是「没实现」，是「明确拒绝」。</p>
 *
 * <p><b>改后要守的三件事</b>：</p>
 * <ol>
 *   <li>真的能读到结论（不是"不抛异常"就算完）；</li>
 *   <li>语义对齐：<b>旧 approve 不许一直有效</b>（GitLab 是可撤销的状态位，GitHub 是事件流）；</li>
 *   <li>描述回填<b>先读再写、只在变化时写</b>——每次认领都 PATCH 一次，等于给所有关注者刷通知。</li>
 * </ol>
 */
@SpringBootTest
@Transactional
class GitHubModeBApprovalTest {

    private static final String PR = "7";

    @Autowired
    private GitLabSyncService gitLabSyncService;
    @Autowired
    private GitHubApiClient gitHubApiClient;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Repo githubRepo(String tag) {
        Repo repo = new Repo();
        repo.setId(idGenerator.nextId());
        repo.setProvider("GITHUB");
        repo.setName("GitHub 认领仓库" + repo.getId());
        repo.setRepoKey("winc218/mode-b-" + tag + "-" + repo.getId());
        repo.setGitlabUrl("https://github.com/winc218/mode-b-" + tag + ".git");
        repo.setResponsibility("GitHub 模式B 认领用例");
        return repoRepository.save(repo);
    }

    // ---------- 判据①：不再是 400，而且结论是对的 ----------

    @Test
    @DisplayName("① GitHub PR 最新 review 为 APPROVED → approve 通过（不再抛「尚未支持 GitHub」）")
    void approvalIsReadableOnGitHub() {
        Repo repo = githubRepo("approved");
        gitHubApiClient.simulateMockPull(repo.getRepoKey(), PR, "open", "说明", null);
        gitHubApiClient.simulateMockReview(repo.getRepoKey(), PR, "alice", "APPROVED",
                "2026-11-20T10:00:00Z");

        GitLabSyncService.MrApprovalResult result = assertDoesNotThrow(
                () -> gitLabSyncService.verifyMrApproval(repo.getId(), PR));

        assertTrue(result.supported(), "读到了状态才算 supported");
        assertTrue(result.approved());
        assertEquals("approved", result.stateRaw());
        assertEquals(List.of("alice"), result.approvedBy(), "牵头人归属核对要用这个名字");
        assertEquals(null, result.note(), "通过时不需要解释");
    }

    // ---------- 判据②：旧 approve 不许一直有效 ----------

    @Test
    @DisplayName("② APPROVED 之后又 CHANGES_REQUESTED → 不通过，且理由写明「最新 review 为 CHANGES_REQUESTED」")
    void staleApproveIsBlockedAndExplained() {
        Repo repo = githubRepo("stale");
        gitHubApiClient.simulateMockPull(repo.getRepoKey(), PR, "open", "说明", null);
        gitHubApiClient.simulateMockReviews(repo.getRepoKey(), PR, List.of(
                new GitHubApiClient.Review("alice", "APPROVED", "2026-11-20T10:00:00Z"),
                new GitHubApiClient.Review("alice", "CHANGES_REQUESTED", "2026-11-20T12:00:00Z")));

        GitLabSyncService.MrApprovalResult result = gitLabSyncService.verifyMrApproval(repo.getId(), PR);

        assertTrue(result.supported());
        assertFalse(result.approved(), "两小时前点过 APPROVED 不代表现在还通过");
        assertEquals("changes_requested", result.stateRaw(), "原始状态码进库（不要把中文塞进 approve_state_raw）");
        assertNotNull(result.note());
        assertTrue(result.note().contains("最新 review 为 CHANGES_REQUESTED"), result.note());
    }

    // ---------- PR 状态 ----------

    @Test
    @DisplayName("PR 已合并 → getMrState 返回 merged（绕过检测要用它）")
    void mergedStateIsVisible() {
        Repo repo = githubRepo("merged");
        gitHubApiClient.simulateMockPull(repo.getRepoKey(), PR, "merged", "说明", null);

        assertEquals("merged", gitLabSyncService.getMrState(repo.getId(), PR));
    }

    @Test
    @DisplayName("approve 人列表走同一条链路（归属核对）")
    void approversAreExposed() {
        Repo repo = githubRepo("approvers");
        gitHubApiClient.simulateMockPull(repo.getRepoKey(), PR, "open", "说明", null);
        gitHubApiClient.simulateMockReviews(repo.getRepoKey(), PR, List.of(
                new GitHubApiClient.Review("alice", "APPROVED", "2026-11-20T10:00:00Z"),
                new GitHubApiClient.Review("bob", "APPROVED", "2026-11-20T10:05:00Z")));

        assertEquals(List.of("alice", "bob"),
                gitLabSyncService.getMrApprovers(repo.getId(), PR));
    }

    // ---------- 判据⑤：回填先读再写、只在变化时写 ----------

    @Test
    @DisplayName("⑤ 回填 Reviewed-by：先读现状，只在内容真的变了才 PATCH；重复调用不再 PATCH")
    void backfillReadsThenPatchesOnlyOnce() {
        Repo repo = githubRepo("backfill");
        gitHubApiClient.simulateMockPull(repo.getRepoKey(), PR, "open", "客户自己写的发布说明\n", null);

        gitLabSyncService.backfillReviewedBy(repo.getId(), PR, "张开发", "zhang@abc-bank.com");
        gitLabSyncService.backfillReviewedBy(repo.getId(), PR, "张开发", "zhang@abc-bank.com");

        assertEquals(1, countCalls("updateMergeRequestDescription " + repo.getRepoKey() + "#" + PR),
                "第二次内容没变，不该再 PATCH（每次 PATCH 都会给关注者刷一条通知）");
        String body = gitHubApiClient.mockPullDescription(repo.getRepoKey(), PR);
        assertTrue(body.startsWith("客户自己写的发布说明"), "客户原有描述必须保留：" + body);
        assertTrue(body.contains("## 认领"), body);
        assertTrue(body.contains("Reviewed-by: 张开发 <zhang@abc-bank.com>"), body);
        assertEquals(1, countOccurrences(body, "Reviewed-by:"), "重复回填不许把文案叠成一长串：" + body);
    }

    private int countCalls(String prefix) {
        int n = 0;
        for (String call : gitHubApiClient.callLog()) {
            if (call.startsWith(prefix)) {
                n++;
            }
        }
        return n;
    }

    private static int countOccurrences(String text, String needle) {
        int n = 0;
        int idx = 0;
        while ((idx = text.indexOf(needle, idx)) >= 0) {
            n++;
            idx += needle.length();
        }
        return n;
    }
}
