package com.bank.aird.infra;

import com.bank.aird.config.GitHubConfig;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.enums.AncestryState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 祖先关系解析（E4 的事实来源，V41）：<b>status → AncestryState 的映射与平台差异</b>。
 *
 * <p><b>为什么要单独钉这一层</b>：E4 的整条推理只依赖这一个字段。把它映射错一次
 * （比如 {@code behind} 当成 `ahead`），平台就会在「报告比代码还早」的情况下说
 * 「报告产生于代码之后」——而界面上还带着一堆文件差异当"证据"。</p>
 *
 * <p><b>还要钉住平台差异</b>：GitLab 的 compare 响应里根本没有 status，它是
 * {@link AncestryState#UNSUPPORTED} 而不是 {@link AncestryState#UNKNOWN}；
 * 抹平成「未判定」，用户会对着一件永远不会成功的事反复重试。</p>
 */
class GitHubCompareAncestryTest {

    // ---------- status → 祖先关系 ----------

    @Test
    @DisplayName("ahead → DESCENDANT；behind/diverged → NOT_DESCENDANT；identical → SAME_COMMIT")
    void statusMapping() {
        assertEquals(AncestryState.DESCENDANT, GitHubApiClient.ancestryOfStatus("ahead"));
        assertEquals(AncestryState.NOT_DESCENDANT, GitHubApiClient.ancestryOfStatus("behind"),
                "behind = head 在 base 之前：方向相反，不是后代");
        assertEquals(AncestryState.NOT_DESCENDANT, GitHubApiClient.ancestryOfStatus("diverged"),
                "diverged = 两条线分叉，同样不是后代");
        assertEquals(AncestryState.SAME_COMMIT, GitHubApiClient.ancestryOfStatus("identical"));
    }

    @Test
    @DisplayName("大小写不敏感；缺失/无法识别 → UNKNOWN（绝不默认成 DESCENDANT）")
    void unknownStatusIsUnknown() {
        assertEquals(AncestryState.DESCENDANT, GitHubApiClient.ancestryOfStatus(" AHEAD "));
        assertEquals(AncestryState.UNKNOWN, GitHubApiClient.ancestryOfStatus(null),
                "字段缺失只能是「未知」，默认成后代就是替上游下一个没下过的结论");
        assertEquals(AncestryState.UNKNOWN, GitHubApiClient.ancestryOfStatus(""));
        assertEquals(AncestryState.UNKNOWN, GitHubApiClient.ancestryOfStatus("something-new"));
    }

    // ---------- mock：播种与默认 ----------

    @Test
    @DisplayName("GitHub mock：显式播种祖先关系 → compare 带出来；只播差异不播方向 → UNKNOWN + 提示")
    void githubMockSeeding() {
        GitHubApiClient client = new GitHubApiClient(new GitHubConfig());

        client.simulateMockAncestry("o/r", "base111", "head222", List.of("a/A.java"), AncestryState.DESCENDANT);
        GitLabApiClient.CompareInfo seeded = client.compare("o/r", "base111", "head222", "");
        assertEquals(AncestryState.DESCENDANT, seeded.ancestry());
        assertEquals(1, seeded.count(), "差异与方向互不影响");

        // 只播种差异（既有回查场景）：方向必须留在 UNKNOWN，并留下可检索的提示
        client.simulateMockCompare("o/r2", "base111", "head222", List.of("a/A.java"));
        GitLabApiClient.CompareInfo diffOnly = client.compare("o/r2", "base111", "head222", "");
        assertEquals(AncestryState.UNKNOWN, diffOnly.ancestry(),
                "只播了差异就当成后代，等于让「忘了播种」的用例测出一个假 E4");
        assertTrue(client.callLog().stream().anyMatch(c -> c.contains("请用 simulateMockAncestry")),
                "要留下可检索的提示：" + client.callLog());
    }

    @Test
    @DisplayName("GitLab mock：即使播种了比较结果，祖先关系仍恒为 UNSUPPORTED（平台没有这项能力）")
    void gitlabNeverClaimsAncestry() {
        GitLabApiClient client = new GitLabApiClient(new GitLabConfig());
        client.simulateMockCompare("g/p", "base111", "head222", List.of("a/A.java"));

        GitLabApiClient.CompareInfo info = client.compare("g/p", "base111", "head222", "");

        assertEquals(1, info.count());
        assertEquals(AncestryState.UNSUPPORTED, info.ancestry(),
                "GitLab compare 的响应里没有 status；说成「这次没查到」会让人一直重试");
        assertFalse(info.ancestry() == AncestryState.UNKNOWN);
    }

    @Test
    @DisplayName("四参构造（既有调用方/测试）默认祖先关系为 UNKNOWN，不默认成后代")
    void legacyConstructorIsUnknown() {
        GitLabApiClient.CompareInfo legacy = new GitLabApiClient.CompareInfo(List.of("a"), null, "b", "h");
        assertEquals(AncestryState.UNKNOWN, legacy.ancestry());
        assertTrue(legacy.known(), "差异是已知的，方向才是未知——两者不许互相传染");
    }
}
