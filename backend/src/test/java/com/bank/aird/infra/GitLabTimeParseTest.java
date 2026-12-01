package com.bank.aird.infra;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link GitLabApiClient#parseGitLabTime} 的<b>形状覆盖</b>判据（QA 补，AC1 / AC7 / AC20 的公共前置）。
 *
 * <p><b>为什么必须单独成类</b>：这个方法此前只被<b>间接</b>覆盖——
 * webhook 侧靠 {@code note-diff-new-line.json} 里的 {@code "2024-05-06 09:12:31 UTC"}，
 * REST 侧靠夹具里的 {@code "2024-05-06T09:12:31.000Z"}。两者都能证明"这两个字面量恰好解析对了"，
 * 但证明不了这个方法<b>认识哪些形状</b>，也证明不了"认不出时返回 null 而不是猜一个 now"。
 * 时间列是 NOT NULL，因此"认不出"的直接后果是<b>整条意见被丢弃</b>——
 * 这条分支值得有一条直球用例，而不是靠夹具的运气。</p>
 *
 * <p>断言口径来自设计：返回 null 由调用方决定是"整条丢弃 + WARN"（解析侧）
 * 还是"补一个缺省"（落库侧），<b>本方法自己绝不猜</b>。</p>
 */
class GitLabTimeParseTest {

    @Test
    @DisplayName("webhook 形状：'yyyy-MM-dd HH:mm:ss UTC' —— 空格分隔 + 字面量 UTC")
    void parsesWebhookShape() {
        assertEquals(Instant.parse("2024-05-06T09:12:31Z"),
                GitLabApiClient.parseGitLabTime("2024-05-06 09:12:31 UTC"),
                "GitLab webhook 给的就是这个形状；认不出会导致 webhook 一条都收不进来");
    }

    @Test
    @DisplayName("REST 形状：ISO-8601 带毫秒与 Z")
    void parsesRestShape() {
        assertEquals(Instant.parse("2024-05-06T09:12:31.123Z"),
                GitLabApiClient.parseGitLabTime("2024-05-06T09:12:31.123Z"),
                "discussions 接口给这个形状；与 webhook 形状必须同时支持，否则两条路只有一条能落库");
    }

    @Test
    @DisplayName("带偏移形状：+08:00 换算到 UTC")
    void parsesOffsetShape() {
        assertEquals(Instant.parse("2024-05-06T09:12:31Z"),
                GitLabApiClient.parseGitLabTime("2024-05-06T17:12:31+08:00"),
                "个别版本/自建实例返回带偏移的时间，必须换算而不是当成本地时间直接当 UTC");
    }

    @Test
    @DisplayName("无偏移形状一律按 UTC 解释（GitLab 侧时间就是 UTC，不按服务器时区猜）")
    void parsesOffsetlessShapesAsUtc() {
        assertEquals(Instant.parse("2024-05-06T09:12:31Z"),
                GitLabApiClient.parseGitLabTime("2024-05-06T09:12:31"));
        assertEquals(Instant.parse("2024-05-06T09:12:31Z"),
                GitLabApiClient.parseGitLabTime("2024-05-06 09:12:31"));
    }

    @Test
    @DisplayName("认不出的输入返回 null，绝不猜 now（猜了就等于把「平台何时看见」写成「GitLab 何时写的」）")
    void returnsNullInsteadOfGuessing() {
        assertNull(GitLabApiClient.parseGitLabTime(null));
        assertNull(GitLabApiClient.parseGitLabTime(""));
        assertNull(GitLabApiClient.parseGitLabTime("   "));
        assertNull(GitLabApiClient.parseGitLabTime("2024/05/06 09:12:31"), "斜杠分隔不在支持列表里");
        assertNull(GitLabApiClient.parseGitLabTime("yesterday"));
        assertNull(GitLabApiClient.parseGitLabTime("1700000000"), "epoch 秒不是 GitLab 的返回形状");
    }

    @Test
    @DisplayName("已知缺口（记录现状，不是认可）：空格形状带毫秒时解析不出，会被判 MALFORMED 整条丢弃")
    void fractionalSecondsInSpaceShapeIsNotSupported() {
        // 现状：TIME_PATTERNS 里的 'yyyy-MM-dd HH:mm:ss ''UTC''' 不容纳 ".123"，
        // 而 Instant/OffsetDateTime 都不接受空格分隔。若客户实例真的返回这个形状，
        // 平台会 WARN + 整条丢弃（而不是落一条时间为空的意见——时间列 NOT NULL，猜 now 更糟）。
        // 本条断言的是"现状如此"，将来补上容错时这条会红，届时需连同设计一起更新。
        assertNull(GitLabApiClient.parseGitLabTime("2024-05-06 09:12:31.123 UTC"));
    }
}
