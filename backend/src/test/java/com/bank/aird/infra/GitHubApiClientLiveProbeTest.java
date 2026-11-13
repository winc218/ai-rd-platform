package com.bank.aird.infra;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>真实出站</b>自测：打真的 {@code api.github.com}，证明 GitHub 适配层不是「只在 Mock 里能过」。
 *
 * <p>默认不跑（需要外网 + 真 PAT），启用方式：</p>
 * <pre>
 *   GITHUB_LIVE_PROBE=true GITHUB_LIVE_REPO=winc218/ai-rd-e2e-trial-20261109 \
 *   GITHUB_LIVE_TOKEN=$DSH_SECRET_GITHUB_PAT  mvn test -Dtest=GitHubApiClientLiveProbeTest
 * </pre>
 *
 * <p><b>纪律（写死在这里，不靠人记）：</b></p>
 * <ol>
 *   <li>只碰 {@code GITHUB_LIVE_REPO}，并且<b>拒绝</b>任何含 {@code ai-rd-platform} 的仓库——
 *       产品仓库不该被自测污染，写错一次就是事故。</li>
 *   <li>只开临时分支 {@code platform-selftest-<日期>}，<b>绝不往 base 分支提交</b>。</li>
 *   <li>方法体用 try/finally 兜底清理：无论断言成功还是抛异常，都关 PR、删分支。</li>
 *   <li>跑之前和跑之后各取一次 base 分支 HEAD SHA，断言<b>一个字节都没动</b>。</li>
 * </ol>
 */
@EnabledIfEnvironmentVariable(named = "GITHUB_LIVE_PROBE", matches = "true")
class GitHubApiClientLiveProbeTest {

    private static final String BASE = System.getenv().getOrDefault("GITHUB_LIVE_BASE", "main");

    private final GitHubApiClient client = new GitHubApiClient(liveConfig());

    private static com.bank.aird.config.GitHubConfig liveConfig() {
        com.bank.aird.config.GitHubConfig cfg = new com.bank.aird.config.GitHubConfig();
        cfg.setEnabled(true);
        cfg.setMock(false);
        cfg.setEndpoint(System.getenv().getOrDefault("GITHUB_LIVE_ENDPOINT", "https://api.github.com"));
        cfg.setToken(null); // token 显式按调用传入，不落到配置对象里
        cfg.setTimeoutSeconds(30);
        cfg.setApiVersion("2022-11-28");
        return cfg;
    }

    private String repo() {
        String r = System.getenv().getOrDefault("GITHUB_LIVE_REPO", "winc218/ai-rd-e2e-trial-20261109");
        assertFalse(r.toLowerCase().contains("ai-rd-platform"),
                "禁止对产品仓库做真实自测：" + r);
        return r;
    }

    private String token() {
        String t = System.getenv("GITHUB_LIVE_TOKEN");
        assertNotNull(t, "需要 GITHUB_LIVE_TOKEN（从 $DSH_SECRET_GITHUB_PAT 传入，不要写进任何文件）");
        return t;
    }

    @Test
    void fullChainAgainstRealGithubThenCleanUp() throws Exception {
        String repo = repo();
        String token = token();
        String branch = "platform-selftest-" + LocalDate.now();

        String baseShaBefore = client.getBranch(repo, BASE, token).commitSha();
        assertNotNull(baseShaBefore, "base 分支必须存在，否则后续比较没有基准");

        String prUrl = null;
        try {
            // 1) 建分支：GitHub 必须先读 base 的 SHA 再建 ref
            GitLabApiClient.BranchInfo created = client.createBranch(repo, branch, BASE, token);
            assertTrue(created.exists(), "建分支失败：" + created);
            assertNotNull(created.commitSha());
            assertEquals(baseShaBefore, created.commitSha(), "新分支必须从 base 当前 HEAD 拉出");
            assertEquals(branch, created.name());

            // 2) 提交：走 Git Data 三连（tree → commit → 更新 ref），不是 Contents API
            CommitPublisher.CommitResult commit = client.commitFiles(repo, branch, "test: 平台自测提交（请勿合并）",
                    List.of(new CommitPublisher.FileBlob("create", "selftest/README-selftest.md",
                            "# 平台自测\n\n本文件由 ai-rd-platform 的 GitHub 适配层自测生成，用于验证提交链路，跑完即删。\n")),
                    new CommitPublisher.GitAuthor("platform-selftest", "selftest@example.com"), token);
            assertNotNull(commit, "提交返回 null");
            assertNotNull(commit.sha(), "提交必须有真实 commit SHA");
            assertTrue(commit.fileCount() >= 1);

            // 分支头必须前进到新 commit
            GitLabApiClient.BranchInfo afterCommit = client.getBranch(repo, branch, token);
            assertEquals(commit.sha(), afterCommit.commitSha(), "分支头应指向刚提交的 commit");

            // 3) MR：GitHub 是 pulls，且 approve 明确未支持（这里只验创建）
            GitLabApiClient.MrInfo mr = client.createMergeRequest(repo, branch, BASE,
                    "平台自测：GitHub 适配层（请勿合并）",
                    "由 ai-rd-platform GitHub 适配层自测自动创建，验证后关闭并删除分支。", token);
            assertTrue(mr.exists(), "建 MR 失败");
            assertNotNull(mr.iid());
            prUrl = mr.webUrl();
            assertNotNull(prUrl);

            // 4) 打包下载：zipball，应真的是一份 zip
            byte[] archive = client.getProjectArchive(repo, branch, "zip", token);
            assertNotNull(archive);
            assertTrue(archive.length > 100, "zip 太小，可能不是真的产物：" + archive.length);
            assertEquals('P', (char) archive[0]);
            assertEquals('K', (char) archive[1]);

            // 5) base 分支全程未被动过
            assertEquals(baseShaBefore, client.getBranch(repo, BASE, token).commitSha(),
                    "base 分支被改动了，这是严重违规");
        } finally {
            if (prUrl != null) {
                closePullRequest(prUrl, token);
            }
            deleteBranch(repo, branch, token);
        }
    }

    /** 用裸 HTTP 清理，不进产品代码——清理不是产品能力。 */
    private void deleteBranch(String repo, String branch, String token) throws Exception {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("https://api.github.com/repos/" + repo + "/git/refs/heads/" + branch))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .DELETE().build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        System.out.println("[cleanup] DELETE branch " + branch + " -> " + resp.statusCode());
        assertTrue(resp.statusCode() == 204 || resp.statusCode() == 422,
                "删分支失败：" + resp.statusCode() + " " + resp.body());
    }

    private void closePullRequest(String prUrl, String token) throws Exception {
        String number = prUrl.substring(prUrl.lastIndexOf('/') + 1);
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("https://api.github.com/repos/" + repo() + "/pulls/" + number))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/vnd.github+json")
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"state\":\"closed\"}"))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        System.out.println("[cleanup] close PR #" + number + " -> " + resp.statusCode());
    }
}
