package com.bank.aird.infra;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 死形参闸门：方法签名里的每个形参，都必须在方法体内至少被读一次。
 *
 * <p><b>为什么要单独立一条</b>：死形参是编译器<b>不会</b>报、测试<b>不可能</b>抓的一类缺陷。
 * 它不影响任何行为（所以没有测试会红），但会给读代码的人一个「这里已经传了、已经在用了」的错觉。
 * 首次上线时 {@code RealAiGateway.invoke(..., String parseStage)} 就是这样：七个调用点各自老老实实
 * 传了阶段名，方法体里一次都没读过——因为 stage 的真值来自 {@code ctx.skillStage()}。</p>
 *
 * <p><b>为什么用源码扫描而不是反射</b>：反射能看到形参类型和个数，看不到「方法体有没有读它」。
 * 这个判据要问的恰恰是后者，只能看源码。</p>
 *
 * <p><b>例外清单为什么必须结构化</b>：这条判据第一次跑就在真实代码上抓出 24 处，
 * 不可能一次修完。给一份「正则豁免」或「文件级豁免」都会静默失效——今天 {@code TRI_SITES}
 * 加了两项就再没人动过。所以清单写成 {@code 文件|方法|形参} 三键的条目表，
 * 并配三条自证判据（见 {@link #allowlistHasNoStaleEntries()}、{@link #debtBaselineOnlyDecreases()}）：
 * 条目引用的形参一旦不存在就判红（不许烂在清单里），debt 条目总数只许减不许增（不许把新缺陷塞进清单）。</p>
 *
 * <p><b>这条判据的已知盲区（刻意保留，宁可漏也不误伤）</b>：
 * <ul>
 *   <li>形参只出现在注释或字符串字面量里——本实现会先剥掉注释与字面量再数，所以这种情况仍然会红。</li>
 *   <li>形参被赋值但从未被读（{@code x = 1;}）——本实现只数出现次数，会判绿。这是假绿，
 *       但它比「把整类漏掉」轻，且这种写法在本仓库不存在。</li>
 *   <li>无法可靠解析的声明（注解处理器生成的、极不常规的换行）会被跳过而不是误判——
 *       跳过的条数会打在失败信息里，便于下一次收窄。</li>
 *   <li>同名重载方法的死形参：清单键不含行号，故两个重载若有同名死形参只能登记成一条。
 *       本仓库暂未出现这种形状；出现时这条判据会少报一条，不会误报。</li>
 * </ul>
 */
class NoDeadParameterTest {

    /**
     * 方法声明的候选行。
     *
     * <p><b>为什么必须要求访问修饰符</b>：这个仓库里一个方法调用和一个方法声明在头几列上长得几乎一样
     * （{@code delegate(x, y)} / {@code new Decision(MOCK, null, false)} 都能匹配一个宽松的正则）。
     * 第一版没要求修饰符，结果在 200 多个源文件上扫出上百条「死形参」，全是调用点——那不是判据，
     * 那是一个把所有人都逼去改规则的噪音源。<b>形参声明必须带 {@code public|private|protected}</b>
     * （包私有方法在本仓库里不存在，实测 {@code grep -E "^\s{4}\w[\w.<>\[\], ]*\s+\w+\(" } 为 0）。</p>
     *
     * <p><b>为什么还要排除 record/class/enum/interface</b>：{@code public record AiResult<T>(...)}
     * 的「形参」是组件，通过访问器隐式被读，在方法体里当然找不到——它不是死形参。</p>
     */
    private static final Pattern DECL = Pattern.compile(
            "^\\s{1,12}(?:@\\w+(?:\\([^)]*\\))?\\s+)*"
                    + "(?:public|private|protected)\\s+"
                    + "(?:static\\s+|final\\s+|synchronized\\s+|abstract\\s+|default\\s+|native\\s+|strictfp\\s+)*"
                    + "([\\w.$<>\\[\\],\\s?]+?)\\s+(\\w+)\\s*\\(");

    /** 声明里出现这些关键字说明它是类型声明而不是方法声明。 */
    private static final Pattern TYPE_KEYWORD = Pattern.compile("\\b(record|class|enum|interface)\\b");

    /**
     * 例外清单的分类，只有两种。
     *
     * <ul>
     *   <li>{@code framework} — 容器/框架按签名约定要求的形参。删掉它等于改坏契约
     *       （{@code @ExceptionHandler} 的 {@code ex}、{@code @PathVariable} 的 {@code id}、
     *       {@code CommandLineRunner.run(ApplicationArguments)} 的 {@code args}）。不是缺陷。</li>
     *   <li>{@code debt} — 真死形参。就是缺陷，只是还没轮到修。只许减不许增。</li>
     * </ul>
     */
    private enum Category { framework, debt }

    /**
     * 一条例外。
     *
     * <p><b>为什么键是「文件|方法|形参」而不是行号</b>：行号每次改动都会漂，
     * 一张按行号维护的清单三天后就没人敢动——它既验不了新缺陷，也删不掉旧条目。
     * 三键在代码移动、行号变化时仍然稳定。</p>
     *
     * @param file     相对 {@code src/main/java} 的路径，{@code /} 分隔
     * @param method   方法名
     * @param param    形参名
     * @param category framework / debt
     * @param why      为什么先不修（debt 必填；framework 写清是哪条框架约定）
     */
    private record Entry(String file, String method, String param, Category category, String why) {
        String key() {
            return file + "|" + method + "|" + param;
        }
    }

    /**
     * 例外清单。
     *
     * <p><b>这份清单本身就是「还欠多少」的账本</b>：debt 条目 16 条，每条都写着为什么不现在修。
     * 修掉一条就把对应行删掉——{@link #allowlistHasNoStaleEntries()} 会逼你删，
     * 因为条目指向的形参一旦不再是死形参，那条清单项就过期了。</p>
     */
    private static final List<Entry> ALLOWLIST = List.of(
            // ---------- framework：框架按签名约定要求，删了就改坏契约 ----------
            new Entry("com/bank/aird/common/GlobalExceptionHandler.java", "handleAccessDenied", "ex",
                    Category.framework, "@ExceptionHandler 异常处理方法的标准形参，Spring 按签名注入"),
            new Entry("com/bank/aird/common/GlobalExceptionHandler.java", "handleMaxUpload", "ex",
                    Category.framework, "@ExceptionHandler 异常处理方法的标准形参，Spring 按签名注入"),
            new Entry("com/bank/aird/common/GlobalExceptionHandler.java", "handleNoResource", "ex",
                    Category.framework, "@ExceptionHandler 异常处理方法的标准形参，Spring 按签名注入"),
            new Entry("com/bank/aird/controller/PlanSprintController.java", "removeStory", "id",
                    Category.framework, "@PathVariable 路径变量绑定在 URL 模板里，删形参等于删路由段"),
            new Entry("com/bank/aird/controller/RepoIndexController.java", "fullIndex", "request",
                    Category.framework, "@RequestBody(required=false) 请求体绑定，删形参等于拒收可选请求体"),
            new Entry("com/bank/aird/init/DataInitializer.java", "run", "args",
                    Category.framework, "CommandLineRunner.run(ApplicationArguments) 接口签名，删了就不实现该接口"),
            new Entry("com/bank/aird/service/GenerationTaskRecovery.java", "run", "args",
                    Category.framework, "CommandLineRunner.run(ApplicationArguments) 接口签名，删了就不实现该接口"),
            new Entry("com/bank/aird/service/skill/SkillBaselineBackfill.java", "run", "args",
                    Category.framework, "CommandLineRunner.run(ApplicationArguments) 接口签名，删了就不实现该接口"
                            + "（回填逻辑在 backfill() 里，单测直接调它，不经过启动参数）"),

            // ---------- debt：真死形参，还没轮到修 ----------
            new Entry("com/bank/aird/ai/AiRunMeta.java", "withReview", "reviewRunId",
                    Category.debt, "本应把评审留痕 id 串进下一跳 meta，现在直接丢了；改它要动调用链，不在本批"),
            // MockAiGateway.specReview 的 spec 形参已于 2026-11-15 用上（留痕写 specVersion，
            // 供 ③ 预评审读侧按版本匹配）。这条 debt 因此失效——守卫自己报出来的，
            // 不是我们想起来删的：NoDeadParameterTest.allowlistHasNoStaleEntries。
            new Entry("com/bank/aird/ai/PromptAssembler.java", "buildSystemPrompt", "skill",
                    Category.debt, "提示词装配本该按 skill 取覆盖，现在只用 version；属未接完的能力"),
            new Entry("com/bank/aird/ai/PromptAssembler.java", "buildSystemPrompt", "vars",
                    Category.debt, "变量注入走的是 hash 化文本，vars 未参与判定；属未接完的能力"),
            new Entry("com/bank/aird/ai/RealAiGateway.java", "fileResults", "forceBlockFile",
                    Category.debt, "「强制阻断」开关没接线，删它要确认所有调用点的语义"),
            new Entry("com/bank/aird/infra/GitHubApiClient.java", "getProjectArchive", "format",
                    Category.debt, "只支持 zipball，format 分支未实现；等 GitLab tar 那批一起收"),
            new Entry("com/bank/aird/service/AutoLoopOrchestrator.java", "resolveMaxRetry", "stage",
                    Category.debt, "注释自述「阶段级暂未配置化，走全局」——接上阶段级配置时它会变活"),
            new Entry("com/bank/aird/service/AutoLoopOrchestrator.java", "parseFileResults", "requirement",
                    Category.debt, "空值兜底只用 aiResult，requirement 未参与；删它是行为无关的小改，排下一批"),
            new Entry("com/bank/aird/service/codegen/ConflictPrecheckService.java", "dependencies", "repoId",
                    Category.debt, "只按需求级查依赖，仓库级过滤未实现"),
            new Entry("com/bank/aird/service/DocxExportService.java", "htmlToDocx", "title",
                    Category.debt, "文档标题未写进 docx 属性；属导出保真度的欠账"),
            new Entry("com/bank/aird/service/MockAiService.java", "codeFile", "req",
                    Category.debt, "Mock 产码只用 story，req 未参与；删它是行为无关的小改"),
            new Entry("com/bank/aird/service/MockAiService.java", "testFile", "req",
                    Category.debt, "Mock 单测只用 story，req 未参与；删它是行为无关的小改"),
            new Entry("com/bank/aird/service/MockAiService.java", "apiFile", "req",
                    Category.debt, "Mock 接口用例只用 story，req 未参与；删它是行为无关的小改"),
            new Entry("com/bank/aird/service/RequirementService.java", "updateDocument", "operator",
                    Category.debt, "覆盖正文时未记操作人；留痕缺口，要连审计一起补"),
            new Entry("com/bank/aird/service/SkillService.java", "reorder", "stage",
                    Category.debt, "排序未校验 skill 是否属于该阶段；是缺陷不是纯死形参，需先补校验再删"),
            new Entry("com/bank/aird/service/SpecDocService.java", "exportDecision", "requirementId",
                    Category.debt, "导出结论只看默认模板有无，未按需求定制；属未接完的能力")
    );

    /**
     * debt 条目数基线。**只许减不许增。**
     *
     * <p>把新发现的死形参塞进清单就必须改这个数，而改大它意味着「我知道这里又死了一个，但我不修」——
     * 那正是这张清单要防的事。修掉一条时把它减一，顺带删掉对应清单项。</p>
     */
    private static final int DEBT_BASELINE = 16;

    @Test
    void everyParameterIsReadInTheBody() {
        List<Violation> violations = new ArrayList<>();
        Set<String> skipped = new LinkedHashSet<>();
        List<Path> files = mainJavaFiles();

        for (Path file : files) {
            String raw;
            try {
                raw = Files.readString(file, StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new AssertionError("读不了源码：" + file, e);
            }
            String code = stripCommentsAndLiterals(raw);
            scanFile(file, code, violations, skipped);
        }

        assertTrue(files.size() > 100, "扫描到的源文件太少（" + files.size() + "），路径可能没定对");

        Set<String> allowed = new LinkedHashSet<>();
        for (Entry e : ALLOWLIST) {
            allowed.add(e.key());
        }
        List<Violation> unexplained = new ArrayList<>();
        for (Violation v : violations) {
            if (!allowed.contains(v.key())) {
                unexplained.add(v);
            }
        }

        assertTrue(unexplained.isEmpty(),
                "这些方法声明了形参却从未在方法体里读过（死形参，编译器不报、测试抓不到）：\n  "
                        + String.join("\n  ", unexplained.stream().map(Violation::render).toList())
                        + "\n若确属框架约定或本轮不修，请登记进 NoDeadParameterTest.ALLOWLIST（category + why），"
                        + "debt 条目必须同时调整 DEBT_BASELINE —— 只许减不许增。"
                        + (skipped.isEmpty() ? "" : "\n（另有 " + skipped.size() + " 个声明无法可靠解析，已跳过："
                        + skipped + "）"));
    }

    /**
     * 自证 ①：清单里每一条都必须仍指向一个真实存在的死形参。
     *
     * <p><b>这条比清单本身更重要</b>：不加它，半年后清单会变成一张没人敢动、也验不了的名单——
     * 有人把形参修掉了却没删清单项，清单照样绿，于是它既放过了新缺陷又记着一笔假账。</p>
     */
    @Test
    void allowlistHasNoStaleEntries() {
        List<Violation> violations = new ArrayList<>();
        for (Path file : mainJavaFiles()) {
            String raw;
            try {
                raw = Files.readString(file, StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new AssertionError("读不了源码：" + file, e);
            }
            scanFile(file, stripCommentsAndLiterals(raw), violations,
                    new LinkedHashSet<>());
        }
        Set<String> actual = new LinkedHashSet<>();
        for (Violation v : violations) {
            actual.add(v.key());
        }
        List<String> stale = new ArrayList<>();
        for (Entry e : ALLOWLIST) {
            if (!actual.contains(e.key())) {
                stale.add(e.key() + " —— 该形参已不再是死形参（已修好或方法改名/删除），请从 ALLOWLIST 删掉这条");
            }
        }
        assertTrue(stale.isEmpty(), "例外清单里有过期条目，说明它已经没在挡任何东西了：\n  "
                + String.join("\n  ", stale));
    }

    /**
     * 自证 ②③：debt 条目只许减不许增。
     *
     * <p>framework 条目不算欠账（它们本来就不该改），所以基线只数 debt。
     * 这条同时挡住「把新发现的死形参塞进清单就当修好了」——那种做法会让清单变成白名单。</p>
     */
    @Test
    void debtBaselineOnlyDecreases() {
        long debt = ALLOWLIST.stream().filter(e -> e.category() == Category.debt).count();
        assertTrue(debt <= DEBT_BASELINE,
                "debt 条目 " + debt + " 条，超过基线 " + DEBT_BASELINE + " 条。"
                        + "新增死形参不许登记进清单（那是把缺陷记成账就放行），只能去修它；"
                        + "确要延长欠账必须改 DEBT_BASELINE 并在代码评审里说明理由。");
        assertTrue(DEBT_BASELINE <= 16,
                "DEBT_BASELINE 一旦被调大，这条判据就变成了白名单。基线只许往下调。");
    }

    /** 正向控制：扫描器必须真的能判红——用同一套逻辑跑一段人造的坏样本。 */
    @Test
    void scannerFlagsASyntheticDeadParameter() {
        String sample = "class Demo {\n"
                + "    private void run(int used, String dead) {\n"
                + "        System.out.println(used);\n"
                + "    }\n"
                + "}\n";
        List<Violation> violations = new ArrayList<>();
        scanFile(Path.of("Demo.java"), stripCommentsAndLiterals(sample), violations, new LinkedHashSet<>());
        assertTrue(violations.stream().anyMatch(v -> v.param().equals("dead")),
                "扫描器没能抓到人造样本里的 dead 形参，说明这条判据恒绿：" + violations);

        // 反向控制：形参只出现在注释/字符串里，也必须判红（剥掉字面量后再数）。
        String sneaky = "class Demo {\n"
                + "    private void run(String dead) {\n"
                + "        // 这里提到 dead 不算读\n"
                + "        System.out.println(\"dead\");\n"
                + "    }\n"
                + "}\n";
        List<Violation> sneakyViolations = new ArrayList<>();
        scanFile(Path.of("Demo.java"), stripCommentsAndLiterals(sneaky), sneakyViolations,
                new LinkedHashSet<>());
        assertTrue(sneakyViolations.stream().anyMatch(v -> v.param().equals("dead")),
                "形参只在注释/字符串里出现时也必须判红，否则这条判据能被注释绕过：" + sneakyViolations);
    }

    // ---------- 扫描 ----------

    /** 一条死形参。{@code key()} 与 {@link Entry#key()} 同构，清单比对靠它。 */
    private record Violation(String file, int line, String method, String param) {
        String key() {
            return file + "|" + method + "|" + param;
        }

        String render() {
            return "src/main/java/" + file + ":" + line
                    + "  " + method + "(...) 的形参 " + param + " 在方法体内从未被读";
        }
    }

    private static void scanFile(Path file, String code, List<Violation> violations, Set<String> skipped) {
        String rel = relativize(file);
        String[] lines = code.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            Matcher m = DECL.matcher(lines[i]);
            if (!m.find()) {
                continue;
            }
            // 类型声明（record/class/enum/interface）的「形参」是组件，隐式通过访问器读，不算死形参
            if (TYPE_KEYWORD.matcher(m.group(0)).find()) {
                continue;
            }
            String methodName = m.group(2);
            // 累积签名（可能跨多行），直到括号配对
            int open = indexOfParen(lines, i, m.end() - 1);
            if (open < 0) {
                skipped.add(file.getFileName() + ":" + (i + 1) + " 签名不完整");
                continue;
            }
            int[] scan = new int[]{open};
            String params = readBalanced(lines, scan, '(', ')');
            if (params == null) {
                skipped.add(file.getFileName() + ":" + (i + 1) + " 形参表不闭合");
                continue;
            }
            List<String> names = paramNames(params);
            if (names.isEmpty()) {
                continue;
            }
            int[] bodyScan = new int[]{scan[0]};
            String body = readBalanced(lines, bodyScan, '{', '}');
            if (body == null) {
                // 抽象方法/接口方法无方法体，跳过
                continue;
            }
            for (String name : names) {
                if (!containsIdentifier(body, name)) {
                    violations.add(new Violation(rel, i + 1, methodName, name));
                }
            }
        }
    }

    /** 绝对路径 → 相对 {@code src/main/java} 的 {@code /} 分隔路径（清单三键的第一键）。 */
    private static String relativize(Path file) {
        String p = file.toString().replace('\\', '/');
        int i = p.indexOf("src/main/java/");
        return i >= 0 ? p.substring(i + "src/main/java/".length()) : p;
    }

    /** 找到声明所属的左括号，返回「行索引*100000+列」编码位置；找不到返回 -1。 */
    private static int indexOfParen(String[] lines, int fromLine, int fromCol) {
        for (int l = fromLine; l < Math.min(lines.length, fromLine + 3); l++) {
            int start = (l == fromLine) ? fromCol : 0;
            int p = lines[l].indexOf('(', start);
            if (p >= 0) {
                return l * 100000 + p;
            }
        }
        return -1;
    }

    /**
     * 从 {@code open} 位置（含）起读一个配对块，返回块内文本（不含两端括号）。
     *
     * @param cursor 单元素数组，进入时是「行索引*100000+列」的编码位置，返回时是块结束后的位置
     */
    private static String readBalanced(String[] lines, int[] cursor, char open, char close) {
        int pos = cursor[0];
        int line = pos / 100000;
        int col = pos % 100000;
        // 找到开括号
        while (line < lines.length) {
            int p = lines[line].indexOf(open, col);
            if (p >= 0) {
                col = p;
                break;
            }
            line++;
            col = 0;
        }
        if (line >= lines.length) {
            return null;
        }
        int depth = 0;
        StringBuilder sb = new StringBuilder();
        for (int l = line; l < lines.length; l++) {
            String text = lines[l];
            int start = (l == line) ? col : 0;
            for (int c = start; c < text.length(); c++) {
                char ch = text.charAt(c);
                if (ch == open) {
                    depth++;
                    if (depth == 1) {
                        continue;
                    }
                } else if (ch == close) {
                    depth--;
                    if (depth == 0) {
                        cursor[0] = l * 100000 + c + 1;
                        return sb.toString();
                    }
                }
                sb.append(ch);
            }
            sb.append('\n');
        }
        return null;
    }

    /** 形参表 → 形参名列表（跳过泛型、注解、final、varargs）。 */
    private static List<String> paramNames(String params) {
        List<String> out = new ArrayList<>();
        for (String part : splitTopLevel(params)) {
            String p = part.trim();
            if (p.isEmpty()) {
                continue;
            }
            // 去掉注解与 final
            p = p.replaceAll("@\\w+(\\([^)]*\\))?", " ").replaceAll("\\bfinal\\b", " ").trim();
            // 取最后一个标识符作为形参名（前面是类型，类型里可能有 . < > [ ] , ?）
            Matcher nm = Pattern.compile("([A-Za-z_$][\\w$]*)\\s*(\\.\\.\\.)?$").matcher(p);
            if (nm.find()) {
                out.add(nm.group(1));
            }
        }
        return out;
    }

    private static List<String> splitTopLevel(String s) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        StringBuilder cur = new StringBuilder();
        for (char ch : s.toCharArray()) {
            if (ch == '<' || ch == '(' || ch == '[') {
                depth++;
            } else if (ch == '>' || ch == ')' || ch == ']') {
                depth--;
            }
            if (ch == ',' && depth == 0) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        if (!cur.isEmpty()) {
            out.add(cur.toString());
        }
        return out;
    }

    private static boolean containsIdentifier(String body, String name) {
        Matcher m = Pattern.compile("(?<![\\w$.])" + Pattern.quote(name) + "(?![\\w$])").matcher(body);
        return m.find();
    }

    // ---------- 预处理 ----------

    /** 把注释与字符/字符串字面量替换成空格，避免「只在注释里提到」被误判成读过。 */
    static String stripCommentsAndLiterals(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int i = 0;
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                while (i < n && src.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
            } else if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                out.append("  ");
                i += 2;
                while (i + 1 < n && !(src.charAt(i) == '*' && src.charAt(i + 1) == '/')) {
                    out.append(src.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i + 1 < n) {
                    out.append("  ");
                    i += 2;
                }
            } else if (c == '"' || c == '\'') {
                char quote = c;
                out.append(' ');
                i++;
                while (i < n) {
                    char d = src.charAt(i);
                    if (d == '\\' && i + 1 < n) {
                        out.append(' ');
                        i++;
                        out.append(src.charAt(i) == '\n' ? '\n' : ' ');
                        i++;
                        continue;
                    }
                    out.append(d == '\n' ? '\n' : ' ');
                    i++;
                    if (d == quote) {
                        break;
                    }
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static List<Path> mainJavaFiles() {
        for (Path root : List.of(Path.of("src", "main", "java"),
                Path.of("..", "src", "main", "java"),
                Path.of("backend", "src", "main", "java"))) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> s = Files.walk(root)) {
                List<Path> out = s.filter(p -> p.toString().endsWith(".java")).sorted().toList();
                if (!out.isEmpty()) {
                    return out;
                }
            } catch (IOException e) {
                throw new AssertionError("扫描源码目录失败：" + root, e);
            }
        }
        throw new AssertionError("找不到 src/main/java，工作目录是 " + Path.of("").toAbsolutePath());
    }
}
