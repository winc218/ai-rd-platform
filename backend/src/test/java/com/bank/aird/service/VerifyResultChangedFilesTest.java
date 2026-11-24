package com.bank.aird.service;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.Repo;
import com.bank.aird.enums.RepoType;
import com.bank.aird.infra.GitHubApiClient;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P7 事实层：回查必须把<b>变更文件清单</b>带出来，且"未知"与"没有变更"是两件事。
 *
 * <p><b>为什么这条值得单独钉</b>：差额 = 变更集合 − 包内集合。若清单在"读不到"时落成空列表，
 * 差额恒为空，界面会写「本次提交的全部变更均在核对范围内」——<b>把一次上游抖动变成一句最强的保证</b>。
 * 这正是本仓栽过四次的坑（{@code changedCount=null} vs {@code 0}、覆盖率"未采集" vs {@code 0.0%}、
 * {@code NOT_VERIFIED} vs {@code FAIL}、{@code applied=false} vs "一致"）。</p>
 *
 * <p>同时钉住"路径在出口就已经归一化"：对账侧不该再猜平台给的路径是什么形状，
 * 归一化只能有 {@code PathNorm} 一份。</p>
 */
@SpringBootTest
class VerifyResultChangedFilesTest {

    private static final String BASE = "base1234567890base1234567890base12345678";
    private static final String CODE = "c0de1111aaaa2222bbbb3333cccc4444dddd5555";
    private static final String BRANCH = "feature/REQ-CHANGED-FILES";

    @Autowired
    private GitLabSyncService gitLabSyncService;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private RepoService repoService;
    @Autowired
    private IdGenerator idGenerator;

    @BeforeEach
    void resetMock() {
        gitLabApiClient.resetMock();
    }

    // ---------- ① 有基线 + compare 成功 → 清单带出来且已归一化 ----------

    @Test
    @DisplayName("① 有基线：changedFiles 带出来、路径已归一化、complete=true、变更数与清单同源")
    void changedFilesAreCarriedAndNormalized() {
        Repo repo = repo("carried");
        seedBranchAndCommit(repo);
        // 故意混进反斜杠与 ./ —— 出口必须已经归一化，否则对账侧要再猜一次形状
        gitLabApiClient.simulateMockCompare(repo.getRepoKey(), BASE, CODE,
                List.of("a/B.java", ".\\c\\D.java", "./e/F.java"));

        GitLabSyncService.VerifyResult r = gitLabSyncService.verifyBranchAndCommit(
                repo.getId(), BRANCH, CODE, null, null, BASE, "main");

        assertNotNull(r.changedFiles(), "按基线比较成功就必须给出清单");
        assertEquals(List.of("a/B.java", "c/D.java", "e/F.java"), r.changedFiles(),
                "路径必须在出口归一化（PathNorm），对账侧不该再猜形状");
        assertTrue(r.changedFilesComplete(), "GitLab 的 compare 不截断");
        assertEquals(3, r.changedFileCount(), "变更数与清单同源，不能一个说 3 一个给 2 条");
        assertEquals(r.changedFileCount(), r.changedFiles().size());
    }

    // ---------- ② 无基线 → null（不是空列表） ----------

    @Test
    @DisplayName("② 无基线：changedFiles 必须是 null，不许是空列表")
    void withoutBaseChangedFilesIsNull() {
        Repo repo = repo("nobase");
        seedBranchAndCommit(repo);

        GitLabSyncService.VerifyResult r = gitLabSyncService.verifyBranchAndCommit(
                repo.getId(), BRANCH, CODE, null, null, null, null);

        assertNull(r.changedFiles(),
                "无基线时「这个提交改了哪些文件」与「分支相对基线改了什么」不是同一把尺子，"
                        + "拿它当差额会算出一堆假文件；只能是 null（未知）");
        assertFalse(r.changedFilesComplete());
        assertFalse(r.comparedWithBase());
    }

    // ---------- ③ compare 读失败 → null（不是空列表） ----------

    @Test
    @DisplayName("③ compare 读失败：changedFiles 必须是 null——空列表会被读成「全部在核对范围内」")
    void compareFailureYieldsNullNotEmpty() {
        Repo repo = repo("cmpfail");
        seedBranchAndCommit(repo);
        gitLabApiClient.simulateMockCompareFailure(repo.getRepoKey(), BASE, CODE, "模拟上游 500");

        GitLabSyncService.VerifyResult r = gitLabSyncService.verifyBranchAndCommit(
                repo.getId(), BRANCH, CODE, null, null, BASE, "main");

        assertNull(r.changedFiles(), "读不到 ≠ 没有变更：null 才是「未知」");
        assertNull(r.changedFileCount(), "变更数同样必须是 null，不能是 0");
        assertFalse(r.passed(), "未知不许当成通过");
    }

    // ---------- ④ GitHub 300 条上限 → 不完整 ----------

    @Test
    @DisplayName("④ GitHub compare 达到 300 条 → 判为可能被截断（恰好 300 无法区分，按不完整处理）")
    void gitHubCompareFileCapMarksIncomplete() {
        assertFalse(GitHubApiClient.compareTruncated(299));
        assertTrue(GitHubApiClient.compareTruncated(300), "上游在 300 处裁，恰好 300 必须当作可能不完整");
        assertTrue(GitHubApiClient.compareTruncated(301));
    }

    // ==================== 脚手架 ====================

    private void seedBranchAndCommit(Repo repo) {
        gitLabApiClient.simulateMockBranch(repo.getRepoKey(), BRANCH, CODE);
        gitLabApiClient.simulateMockCommit(repo.getRepoKey(), CODE, BRANCH,
                "张开发", "changed@abc-bank.com", "张开发", "changed@abc-bank.com", "feat: x",
                List.of("a/B.java"));
    }

    private Repo repo(String tag) {
        return repoService.create(new RepoCreateRequest("仓库" + tag,
                "changed-" + tag + "-" + idGenerator.nextId(),
                "http://gitlab.intra/x/" + tag + ".git", null, "main", "职责" + tag,
                "Java17", RepoType.BACKEND, "TOKEN", null, null));
    }
}
