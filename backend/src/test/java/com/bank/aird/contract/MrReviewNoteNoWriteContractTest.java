package com.bank.aird.contract;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AC19 契约：{@code GitLabApiClient} 里<b>不存在</b>任何向 MR 写 note / 建 discussion 的路径。
 *
 * <p><b>为什么这条要用源码断言，而不是"跑一遍看有没有写"</b>：没有写调用的代码和
 * "这次恰好没走到写分支"的代码，在运行期长得一模一样。本段的口径是
 * 「平台只做镜像、不向 GitLab 写任何东西」（PRD §一 非目标、§六 交付口径第 1 条）——
 * 这是一条<b>结构性</b>承诺，只能对结构断言。</p>
 *
 * <p>它防的是将来某个人"顺手"加一个"把意见标记为已解决"的方法：那不只是多一个接口，
 * 而是平台开始替评审人作答，与 U2（resolved 只照抄 GitLab）直接冲突。
 * 真要加，必须先改 PRD 与本用例。</p>
 */
class MrReviewNoteNoWriteContractTest {

    private static final Path SOURCE = Path.of("src/main/java/com/bank/aird/infra/GitLabApiClient.java");
    /**
     * 写操作的 HTTP 动词字面量。
     *
     * <p>只看<b>带引号的动词</b>：本类的所有上游调用都经由
     * {@code call("POST", …)} / {@code exec("GET", …)} 这一对私有方法，
     * 因此"动词"只会以字符串字面量出现。不加 {@code .put(} / {@code .post(} 这类形态：
     * {@code Map.put(...)} 也是 {@code .put(}，会把播种 mock 的代码误判成写上游。</p>
     */
    private static final List<String> WRITE_VERBS =
            List.of("\"POST\"", "\"PUT\"", "\"PATCH\"", "\"DELETE\"");

    @Test
    @DisplayName("AC19 源码里没有任何 MR note 写端点（不存在 \"/notes\" 这条路径）")
    void noNotesEndpointAtAll() throws IOException {
        String source = read();

        assertFalse(source.contains("\"/notes\""),
                "GitLabApiClient 里出现了 \"/notes\" 端点。本版平台不向 GitLab 写任何东西（PRD §一 非目标）；"
                        + "要加必须同步改 PRD 与本契约用例，不能悄悄加");
    }

    @Test
    @DisplayName("AC19 discussions 只与 GET 共现：没有 POST/PUT/PATCH/DELETE 出现在讨论相关代码上")
    void discussionsOnlyEverReadWithGet() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (String line : read().split("\n", -1)) {
            String lower = line.toLowerCase(java.util.Locale.ROOT);
            if (!lower.contains("discussion")) {
                continue;
            }
            for (String verb : WRITE_VERBS) {
                if (line.contains(verb)) {
                    offenders.add(line.trim() + "   ← 含写动词 " + verb);
                }
            }
        }

        assertTrue(offenders.isEmpty(),
                "与 discussions 相关的代码出现了写动词。平台对 MR 评审意见是只读镜像，"
                        + "允许的唯一请求是 GET …/discussions：\n" + String.join("\n", offenders));
    }

    @Test
    @DisplayName("AC19 也没有「建 discussion / 加 note / 标 resolved」这类方法名")
    void noWriteShapedMethodNames() throws IOException {
        String lower = read().toLowerCase(java.util.Locale.ROOT);
        for (String forbidden : List.of("creatediscussion", "adddiscussion", "createnote", "addnote",
                "postnote", "updatenote", "resolvenote", "resolvediscussion", "deletenote")) {
            assertFalse(lower.contains(forbidden),
                    "GitLabApiClient 里出现了形如 " + forbidden + " 的方法名。本版只读；"
                            + "「把意见标记为已解决」= 平台替评审人作答，与 U2 冲突");
        }
    }

    @Test
    @DisplayName("AC19 discussions 请求确实只有一处，且是 GET（防止「读一次、写一次」的对称实现）")
    void singleReadOnlyRequest() throws IOException {
        String source = read();
        int occurrences = source.split("\"/discussions\"", -1).length - 1;
        assertTrue(occurrences == 1,
                "discussions 端点应只出现在一处（GET 拉取），实际出现 " + occurrences + " 次：多出来的那处值得单独 review");
        assertTrue(source.contains("exec(\"GET\", pageUrl, null, token)"),
                "取数必须是 GET —— 这是「只做看见」这条口径在代码里的落点");
    }

    private String read() throws IOException {
        assertTrue(Files.exists(SOURCE), "找不到 " + SOURCE.toAbsolutePath()
                + "（surefire 的工作目录应为模块根目录）");
        return Files.readString(SOURCE, StandardCharsets.UTF_8);
    }
}
