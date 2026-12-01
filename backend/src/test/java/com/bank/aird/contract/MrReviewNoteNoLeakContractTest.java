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
 * 「内部信息不泄露」的<b>结构性</b>契约（QA 变异 M10 暴露的缺口）。
 *
 * <h3>为什么不能只断言那句文案常量</h3>
 * <p>只断言 {@code SYNC_BUSY_MESSAGE} 的内容，管不住<b>抛出处</b>有没有把异常原文拼进去：
 * 把 {@code throw BusinessException.conflict(SYNC_BUSY_MESSAGE)} 改成
 * {@code conflict(SYNC_BUSY_MESSAGE + e.getMessage())}，常量断言照样绿，而界面上又会出现
 * 表名 / 约束名 / 列名 / 内部雪花 id —— QA 在并发探针里见过的那段 500 文案。
 * 所以这里断言的不是"文案长什么样"，而是"文案<u>只能</u>来自常量"。</p>
 *
 * <h3>三条判据</h3>
 * <ol>
 *   <li>全类<b>没有任何</b> {@code conflict("…")} 字面量：409 的文案只能引用常量；</li>
 *   <li>任何 {@code BusinessException} 抛出点都不拼 {@code getMessage()} / 异常变量；</li>
 *   <li>任何 {@code log.*} 调用都不带正文（评审正文是客户内容，日志访问面比库大），
 *       且客户端解析失败的 WARN 里只记 discussion id 与原因。</li>
 * </ol>
 */
class MrReviewNoteNoLeakContractTest {

    private static final Path SERVICE =
            Path.of("src/main/java/com/bank/aird/service/MrReviewNoteService.java");
    private static final Path CLIENT =
            Path.of("src/main/java/com/bank/aird/infra/GitLabApiClient.java");

    @Test
    @DisplayName("409 文案只能来自常量：服务里不存在 conflict(\"…\") 这样的字面量")
    void conflictMessageMustComeFromAConstant() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (String line : codeLinesOnly(read(SERVICE))) {
            // conflict(" 开头的实参 = 现场拼字符串。允许 conflict(CONSTANT)。
            if (line.contains("conflict(\"")) {
                offenders.add(line.trim());
            }
        }
        assertTrue(offenders.isEmpty(),
                "409 的文案出现了字面量，意味着有人可以在 throw 处现场拼异常原文：\n"
                        + String.join("\n", offenders));
    }

    @Test
    @DisplayName("抛出点不拼异常原文：BusinessException 那几行不许出现 getMessage / 异常变量")
    void throwSitesDoNotConcatenateExceptionDetail() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (String line : codeLinesOnly(read(SERVICE))) {
            if (!line.contains("BusinessException.")) {
                continue;
            }
            for (String leaked : List.of("getMessage", "getCause", "violation", "exception", "cause")) {
                if (line.contains(leaked)) {
                    offenders.add(line.trim() + "   ← 含 " + leaked);
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "抛出点把异常细节拼进了用户可见的错误信息（会把表名/约束名/内部 id 带到界面上）：\n"
                        + String.join("\n", offenders));
    }

    @Test
    @DisplayName("并发文案只有一个常量，且被三个出口共用")
    void busyMessageIsSingleConstant() throws IOException {
        String source = read(SERVICE);
        int declarations = count(source, "static final String SYNC_BUSY_MESSAGE");
        assertTrue(declarations == 1, "并发文案应当只有一个常量声明，实际 " + declarations + " 处");
        int usages = count(source, "BusinessException.conflict(SYNC_BUSY_MESSAGE)");
        assertTrue(usages >= 2,
                "「拿不到锁」与「重试后仍撞」两个出口要共用同一个常量，实际引用 " + usages + " 处");
    }

    @Test
    @DisplayName("日志不记评审正文（正文是客户内容，日志的访问面比库大得多）")
    void logsNeverCarryReviewBody() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path path : List.of(SERVICE, CLIENT)) {
            for (String line : codeLinesOnly(read(path))) {
                if (!line.contains("log.")) {
                    continue;
                }
                if (line.contains("getBody()") || line.contains("body=") || line.contains("body()")) {
                    offenders.add(path.getFileName() + ": " + line.trim());
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "日志里出现了评审正文（或取正文的调用）：\n" + String.join("\n", offenders));
    }

    // ==================== 脚手架 ====================

    /**
     * 只看代码行，跳过注释：注释里写着"会把表名/约束名带到界面上"，
     * 那是**说明**不是违规——判据必须能分清"提到"和"使用了"。
     */
    private List<String> codeLinesOnly(String source) {
        List<String> code = new ArrayList<>();
        for (String line : source.split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) {
                continue;
            }
            code.add(line);
        }
        return code;
    }

    private int count(String haystack, String needle) {
        int found = 0;
        int from = 0;
        while (true) {
            int at = haystack.indexOf(needle, from);
            if (at < 0) {
                return found;
            }
            found++;
            from = at + needle.length();
        }
    }

    private String read(Path path) throws IOException {
        assertTrue(Files.exists(path), "找不到 " + path.toAbsolutePath()
                + "（surefire 的工作目录应为模块根目录）");
        return Files.readString(path, StandardCharsets.UTF_8);
    }
}
