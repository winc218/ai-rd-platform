package com.bank.aird.contract;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「内部信息不泄露」的<b>结构性</b>契约。
 *
 * <h3>为什么不能只断言那句文案常量</h3>
 * <p>只断言 {@code SYNC_BUSY_MESSAGE} 的内容，管不住<b>抛出处</b>有没有把异常原文拼进去：
 * 把 {@code throw BusinessException.conflict(SYNC_BUSY_MESSAGE)} 改成
 * {@code conflict(SYNC_BUSY_MESSAGE + rootMessage(again))}，常量断言照样绿，而界面上又会出现
 * 表名 / 约束名 / 列名 / 内部雪花 id —— QA 在并发探针里见过的那段 500 文案。</p>
 *
 * <h3>第一版为什么失效（QA 的 M10 就是打穿它）</h3>
 * <p>第一版按<b>变量名字样</b>判断（{@code getMessage} / {@code getCause} / {@code violation} /
 * {@code exception} / {@code cause}）——那是枚举，枚举永远漏。M10 写的是
 * {@code conflict(SYNC_BUSY_MESSAGE + rootMessage(again))}：形参叫 {@code again}、
 * 取根因的 helper 叫 {@code rootMessage}，<b>五个词一个都没命中</b>，
 * 四条契约全绿而界面照泄。</p>
 *
 * <p>现在的判据不看"里面出现了什么"，只看<b>实参长什么样</b>：
 * 必须是一个<b>裸常量标识符</b>（{@code ^[A-Z][A-Z0-9_]*$}）。拼接、字面量、方法调用
 * 一律违规 —— <b>拼接在结构上无处可写</b>。另有一条：取根因的 helper 只许出现在 {@code log.} 语句里。</p>
 *
 * <p>这两条判据自带<b>守卫自检</b>（本类最后两个用例）：把 M10 的写法喂给判据，必须判违规。
 * 没有这一步，守卫自己失效时没人知道——QA 就是这么发现第一版是空壳的。</p>
 */
class MrReviewNoteNoLeakContractTest {

    private static final Path SERVICE =
            Path.of("src/main/java/com/bank/aird/service/MrReviewNoteService.java");
    private static final Path CLIENT =
            Path.of("src/main/java/com/bank/aird/infra/GitLabApiClient.java");

    /** 扫描锚点：本仓所有 409 都经由它抛出。 */
    private static final String CONFLICT_PREFIX = "BusinessException.conflict(";

    /**
     * 允许的"标识符"形态：<b>全大写常量名</b>。
     *
     * <p>为什么不接受任意标识符（例如 {@code message}）：team-lead 的原话是"纯标识符或字符串字面量"，
     * 但小写标识符通常是<b>局部变量</b>，{@code conflict(message)} 里那个 {@code message}
     * 完全可能在上一行被赋成 {@code e.getMessage()}——那就又成了泄露通道。
     * Java 的常量约定是全大写，本类里两个 409 常量（{@code SYNC_BUSY_MESSAGE} /
     * {@code NO_MR_MESSAGE}）都符合。**限制在常量名上，是往安全的方向收紧。**</p>
     */
    private static final Pattern BARE_CONSTANT = Pattern.compile("[A-Z][A-Z0-9_]*");

    @Test
    @DisplayName("409 的实参必须是裸常量：拼接、字面量、方法调用一律违规")
    void conflictThrowSitesAreBareConstants() throws IOException {
        List<String> offenders = conflictViolations(codeLinesOnly(read(SERVICE)));
        assertTrue(offenders.isEmpty(),
                "409 的抛出点实参不是裸常量 —— 只要允许「常量 + 别的什么」，"
                        + "就一定能拼出表名/约束名/内部 id：\n" + String.join("\n", offenders));
    }

    @Test
    @DisplayName("取根因的 helper 只许出现在 log 语句里：它出现在 throw 里就等于泄露")
    void rootCauseHelperNeverReachesTheUser() throws IOException {
        List<String> offenders = rootMessageOutsideLogs(codeLinesOnly(read(SERVICE)));
        assertTrue(offenders.isEmpty(),
                "rootMessage(...) 跑出了日志（它取的是 H2 原文，含表名/索引名/主键值）：\n"
                        + String.join("\n", offenders));
    }

    @Test
    @DisplayName("并发文案只有一个常量声明，且 409 出口引用它而不是现场写一句")
    void busyMessageIsSingleConstant() throws IOException {
        String source = read(SERVICE);
        int declarations = count(source, "static final String SYNC_BUSY_MESSAGE");
        assertEquals(1, declarations, "并发文案应当只有一个常量声明");
        // 撤掉进程内锁之后，"拿不到锁"那个出口不存在了，只剩"重试后仍撞"一处。
        int usages = count(source, "BusinessException.conflict(SYNC_BUSY_MESSAGE)");
        assertTrue(usages >= 1,
                "409 出口要引用常量而不是现场写一句，实际引用 " + usages + " 处");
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

    // ==================== 守卫自检 ====================

    @Test
    @DisplayName("守卫自检：M10 的写法（常量 + rootMessage(again)）必须被判违规")
    void guardCatchesTheMutationThatSlippedThroughNameBasedChecks() {
        assertEquals(List.of(),
                conflictViolations(List.of("throw BusinessException.conflict(SYNC_BUSY_MESSAGE);")),
                "裸常量必须放行");
        assertEquals(List.of(),
                conflictViolations(List.of("throw BusinessException.conflict(NO_MR_MESSAGE);")),
                "另一个合法常量也要放行");

        List<String> m10 = conflictViolations(List.of(
                "throw BusinessException.conflict(SYNC_BUSY_MESSAGE + rootMessage(again));"));
        assertEquals(1, m10.size(),
                "M10 的写法必须被判违规。第一版按「变量名叫不叫 getMessage/violation」判断，"
                        + "而实际形参叫 again、helper 叫 rootMessage —— 词表一个都没命中，"
                        + "4 条契约全绿而界面照泄");

        // 单个字面量<b>放行</b>（team-lead 的口径：字面量不含拼接就不可能泄露内部结构）；
        // 真正要挡的是"拼接/调用/多参"，下面几条就是它们。
        assertEquals(0, conflictViolations(List.of(
                        "throw BusinessException.conflict(\"现场拼的文案\");")).size(),
                "单个字面量放行：它不可能含表名/约束名/主键值");
        assertEquals(1, conflictViolations(List.of(
                        "throw BusinessException.conflict(rootMessage(e));")).size(),
                "直接拿根因当文案同样违规");
        assertEquals(1, conflictViolations(List.of(
                        "throw BusinessException.conflict(String.format(\"%s\", rootMessage(e)));")).size(),
                "String.format 也要判违规");
        assertEquals(1, conflictViolations(List.of(
                        "throw BusinessException.conflict(SYNC_BUSY_MESSAGE, rootMessage(e));")).size(),
                "多参（逗号）也要判违规");
        assertEquals(1, conflictViolations(List.of(
                        "throw BusinessException.conflict(message);")).size(),
                "小写标识符通常是局部变量（可能被赋成 e.getMessage()）→ 判违规，常量必须全大写");

        // 嵌套括号：必须在配对的右括号处截断，不能在内层 ')' 上截断
        assertEquals(1, conflictViolations(List.of(
                "throw BusinessException.conflict(rootMessage(wrap(e)));")).size(),
                "嵌套两层括号也要判违规（拆解见 argumentOf）");
        assertEquals("rootMessage(wrap(e))",
                argumentOf("x(BusinessException.conflict(rootMessage(wrap(e)));", "x(BusinessException.conflict".length()),
                "实参提取必须做括号配对，否则 rootMessage(wrap(e 这种残片会被误当成标识符");

        // 允许的两种形态
        assertEquals(0, conflictViolations(List.of(
                "throw BusinessException.conflict(\"该 MR 正在同步中，请稍后再试。\");")).size(),
                "单个字符串字面量放行（团队约定：字面量不含拼接就不会泄露）");
        assertEquals(0, conflictViolations(List.of(
                "throw BusinessException.conflict(\"含括号 ) 与逗号 , 的字面量\");")).size(),
                "字面量里的括号/逗号不能把括号配对搞乱");
    }

    @Test
    @DisplayName("守卫自检：rootMessage 出现在 throw 里要判违规，出现在 log 里要放行")
    void guardKnowsWhereRootCauseHelperIsAllowed() {
        assertEquals(1, rootMessageOutsideLogs(List.of(
                "throw new IllegalStateException(rootMessage(again));")).size(), "throw 里必须判违规");
        assertEquals(0, rootMessageOutsideLogs(List.of(
                "log.error(\"撞键：\", rootMessage(again));")).size(), "日志里放行");
        assertEquals(0, rootMessageOutsideLogs(List.of(
                "private static String rootMessage(Throwable error) {")).size(), "声明行放行");
        assertEquals(0, rootMessageOutsideLogs(List.of(
                "            log.warn(\"撞键：repo={}\",",
                "                    ref.repoId(), rootMessage(first));")).size(),
                "跨行调用（参数换行）也要放行 —— 第一版按行判断会把这种正确写法误判成违规");
    }

    // ==================== 判据（真实文件与"守卫自检"共用同一份实现） ====================

    /**
     * 找出"409 文案不是裸常量"的调用。
     *
     * <p>判据看的是<b>实参长什么样</b>而不是"实参里出现了哪些词"：后者是枚举，枚举永远漏
     * （见类注释）。这里只接受 {@code ^[A-Z][A-Z0-9_]*$}，于是拼接在结构上无处可写。</p>
     */
    static List<String> conflictViolations(List<String> codeLines) {
        String code = String.join("\n", codeLines);
        List<String> offenders = new ArrayList<>();
        int from = 0;
        while (true) {
            int at = code.indexOf(CONFLICT_PREFIX, from);
            if (at < 0) {
                return offenders;
            }
            int open = at + CONFLICT_PREFIX.length() - 1;
            from = open + 1;
            String argument = argumentOf(code, open);
            if (argument == null) {
                offenders.add(lineAt(code, at) + "   ← 括号不配对，无法判定");
            } else if (!isSafeConflictArgument(argument)) {
                offenders.add(lineAt(code, at) + "   ← 实参是「" + argument.trim() + "」");
            }
        }
    }

    /**
     * 从 {@code openParen}（指向 {@code '('}）取到配对 {@code ')'} 之间的实参文本。
     *
     * <p><b>必须做括号配对，不能用 {@code indexOf(')')}</b>：实参里可能含方法调用
     * （{@code rootMessage(again)}），简单找右括号会在内层 {@code ')'} 处截断，
     * 于是 {@code rootMessage(e} 这种残片反而"看起来像一个标识符"，守卫又被绕过。
     * 同时要跳过字符串/字符字面量里的括号（{@code conflict("a) b")} 是合法的单参调用）。</p>
     */
    static String argumentOf(String code, int openParen) {
        int depth = 0;
        boolean inString = false;
        boolean inChar = false;
        for (int i = openParen; i < code.length(); i++) {
            char c = code.charAt(i);
            if (inString) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (inChar) {
                if (c == '\\') {
                    i++;
                } else if (c == '\'') {
                    inChar = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '\'') {
                inChar = true;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return code.substring(openParen + 1, i);
                }
            }
        }
        return null;
    }

    /** 实参只允许两种形态：全大写常量名，或<b>单个</b>字符串字面量。出现拼接/调用/多参即违规。 */
    static boolean isSafeConflictArgument(String rawArgument) {
        String argument = rawArgument.trim();
        if (argument.isEmpty()) {
            return false;
        }
        if (BARE_CONSTANT.matcher(argument).matches()) {
            return true;
        }
        return isSingleStringLiteral(argument);
    }

    /** 整个实参就是一个字符串字面量（闭合引号必须在末尾，容得下转义与字面量里的括号/逗号）。 */
    static boolean isSingleStringLiteral(String argument) {
        if (!argument.startsWith("\"")) {
            return false;
        }
        int i = 1;
        while (i < argument.length()) {
            char c = argument.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == '"') {
                return i == argument.length() - 1;
            }
            i++;
        }
        return false;
    }

    /**
     * 找出"取根因的 helper 跑出了日志"的调用。
     *
     * <p><b>按语句而不是按行判断</b>：真实代码里 {@code rootMessage(first)} 位于一行 log 调用的
     * 参数换行上，按行看它所属的那一行并没有 {@code log.} —— 第一版把这种正确写法误判成违规。
     * 这里回看到上一个分号，整段语句里出现 {@code log.} 才放行。</p>
     */
    static List<String> rootMessageOutsideLogs(List<String> codeLines) {
        String code = String.join("\n", codeLines);
        List<String> offenders = new ArrayList<>();
        int from = 0;
        while (true) {
            int at = code.indexOf("rootMessage(", from);
            if (at < 0) {
                return offenders;
            }
            from = at + "rootMessage(".length();
            String prefix = code.substring(Math.max(0, at - 40), at);
            if (prefix.contains("String ")) {
                // 声明本身，不是调用
                continue;
            }
            int statementStart = code.lastIndexOf(';', at) + 1;
            String statement = code.substring(Math.min(statementStart, at), at);
            if (!statement.contains("log.")) {
                offenders.add(lineAt(code, at));
            }
        }
    }

    // ==================== 脚手架 ====================

    private static String lineAt(String code, int at) {
        int start = code.lastIndexOf('\n', at) + 1;
        int end = code.indexOf('\n', at);
        return code.substring(start, end < 0 ? code.length() : end).trim();
    }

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
