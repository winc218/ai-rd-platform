package com.bank.aird.service.skill;

import com.bank.aird.common.BusinessException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SKILL.md front-matter 的「能力清单」解析与校验。
 *
 * <p><b>为什么不用通用 YAML 库</b>：这里需要的只是「顶层标量 + 一层列表 + 列表项里的两三个键」，
 * 引入 SnakeYAML 等于把「用户手写、格式随意、错了要给人看得懂的提示」这件小事，
 * 变成「库抛 ScannerException（line 7, column 3）」——那个报错对上传界面的用户没有意义。
 * 所以这里只实现这条窄协议，超出范围的行按「忽略」处理而不是报错。</p>
 *
 * <p><b>它守的是什么</b>：{@code provides} / {@code outputs} 必须是非空列表。
 * 这两个键是「这个包到底能干什么」的唯一机器可读声明；缺了它们，
 * Skill 详情页只能显示一段没人维护的 Markdown，编排层也没法做能力匹配——
 * 也就是说这个包上传成功了，但它在平台里是个黑盒。上游要求这种情况必须在上传时就拦住。</p>
 *
 * <p>支持的写法（够用即可，别当 YAML 用）：</p>
 * <pre>
 * name: 断言引擎            # 标量（首尾引号会被去掉）
 * provides:                 # 块列表
 *   - 断言引擎
 *   - 用例生成
 * requires: [git, maven]    # 行内列表
 * outputs:                  # 对象列表（- key: v + 更深缩进的 k: v）
 *   - name: test-report
 *     type: markdown
 * apiRange: "&gt;=1.0 &lt;2.0"
 * </pre>
 */
public final class SkillManifest {

    /** 结构化解析结果：标量是 String，列表是 List，映射是 Map。 */
    private final Map<String, Object> raw;

    private SkillManifest(Map<String, Object> raw) {
        this.raw = raw;
    }

    /**
     * 解析 Markdown 的 front-matter（{@code ---} 包裹的那段）。
     *
     * <p>没有 front-matter、或 {@code ---} 没闭合时返回空清单 —— 这是刻意的：
     * 「没有清单」是一个可以被 {@link #validate(SkillManifest)} 拦下的合法状态，
     * 而不是一个该在解析期抛的异常（否则缺清单的包会得到一句「解析失败」，说不清缺什么）。</p>
     *
     * @param markdown SKILL.md 全文，可为 null
     * @return 解析结果（永不为 null）
     */
    public static SkillManifest parse(String markdown) {
        Map<String, Object> raw = new LinkedHashMap<>();
        if (markdown == null) {
            return new SkillManifest(raw);
        }
        String text = markdown.replace("\r\n", "\n").replace('\r', '\n');
        // UTF-8 BOM（\uFEFF）：Windows 记事本 / VS Code「以 UTF-8 with BOM 保存」都会带上。
        // 不剥的话 text 不以 "---" 开头 → raw 为空 → 用户明明写了清单却得到「缺少必填项 provides」，
        // 而报错里没有任何线索指向"文件开头有个看不见的字符"。
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        if (!text.startsWith("---")) {
            return new SkillManifest(raw);
        }
        int end = text.indexOf("\n---", 3);
        if (end < 0) {
            return new SkillManifest(raw);
        }
        String frontMatter = text.substring(3, end);
        parseTopLevel(frontMatter.split("\n", -1), raw);
        return new SkillManifest(raw);
    }

    /** 结构化结果（标量 String / 列表 List / 映射 Map）。 */
    public Map<String, Object> raw() {
        return raw;
    }

    /**
     * 取标量值。
     *
     * @return 该键存在且是标量时返回去引号后的字符串；键不存在或值是列表/映射时返回 null
     *     （返回 null 而不是 toString：调用方拿它当 name/version 用，toString 会把
     *     {@code [a, b]} 写进版本号里）
     */
    public String scalar(String key) {
        Object value = raw.get(key);
        return value instanceof String ? (String) value : null;
    }

    /** 该键是否出现过（值可以为空字符串）。 */
    public boolean hasKey(String key) {
        return raw.containsKey(key);
    }

    // ============================================================
    // 校验
    // ============================================================

    /**
     * 校验清单是否符合 Skill 包规范，不合法抛 {@link BusinessException}(400)。
     *
     * <p><b>文案必须是单行</b>：前端错误统一走全局 {@code message.error}（toast），
     * 多行示例会被折成一片、3 秒后消失，用户根本抄不到。所以示例压成行内列表形式
     * （{@code provides: [需求解析, 用例生成]}）写在同一句里，
     * 既保持一行，又给出可直接粘贴的写法。</p>
     *
     * <p><b>文案里必须同时出现「键名」和「当前读到的值」</b>：只说「格式不对」，
     * 用户会去怀疑上传的是不是 .md；点出键名与读到的内容，他才能一眼看出问题在 front-matter 里。</p>
     *
     * @param manifest 待校验清单（null 视同空清单）
     * @throws BusinessException 400：必填键缺失/为空/不是列表/列表元素不是字符串
     */
    public static void validate(SkillManifest manifest) {
        Map<String, Object> raw = manifest == null ? Map.of() : manifest.raw();
        requireNonEmptyList(raw, "provides", "本 Skill 提供的能力", "provides: [需求解析, 用例生成]");
        requireTextItems(raw, "provides", "能力名请直接写", "provides: [需求解析, 用例生成]");
        // outputs 是**例外**：`- name: test-report` + `type: markdown` 是合法写法（产物名 + 类型），
        // 所以这里不校验元素类型，只要求它是非空列表。
        requireNonEmptyList(raw, "outputs", "本 Skill 产出的内容", "outputs: [测试报告(markdown)]");
        requireListIfPresent(raw, "requires", "requires: [git, maven]");
        requireTextItems(raw, "requires", "依赖项请直接写", "requires: [git, maven]");
        requireListIfPresent(raw, "inputs", "inputs: [需求条目, 变更代码]");
        requireTextItems(raw, "inputs", "输入项请直接写", "inputs: [需求条目, 变更代码]");
        // apiRange 选填；接受字符串或映射（如 {min: 1.0, max: 2.0}），此处不做进一步约束
    }

    /** 必填键：必须存在、必须是列表、必须非空。三条文案互不重叠，便于用户自查到底缺什么。 */
    private static void requireNonEmptyList(Map<String, Object> raw, String key,
                                            String purpose, String example) {
        if (!raw.containsKey(key)) {
            throw BusinessException.badRequest(
                    "SKILL.md 的 front-matter 缺少必填项 " + key + "（" + purpose
                            + "）。请在 --- 之间加一行：" + example);
        }
        Object value = raw.get(key);
        if (!(value instanceof List<?> list)) {
            throw BusinessException.badRequest(
                    key + " 的格式不对（当前读到「" + currentValueText(value)
                            + "」）。必须写成列表：" + example + "；或每项一行，行首加「- 」。");
        }
        if (list.isEmpty()) {
            throw BusinessException.badRequest(
                    key + " 是空列表（" + purpose + "）。必须至少写一项：" + example);
        }
    }

    /** 选填键：可以不出现；一旦出现就必须是列表（否则编排层读到的类型不确定）。 */
    private static void requireListIfPresent(Map<String, Object> raw, String key, String example) {
        if (!raw.containsKey(key)) {
            return;
        }
        Object value = raw.get(key);
        if (!(value instanceof List<?>)) {
            throw BusinessException.badRequest(
                    key + " 的格式不对（当前读到「" + currentValueText(value)
                            + "」）。必须写成列表：" + example + "；或每项一行，行首加「- 」。");
        }
    }

    /**
     * 列表元素必须是字符串（只对 provides / requires / inputs 生效，outputs 例外）。
     *
     * <p><b>为什么要管到元素级</b>：{@code - 断言引擎: 是} 这种写法会被解析成键值对，
     * 于是「能力名」里混进了说明文字，落库后详情页渲染成 {@code 断言引擎=是}——
     * 用户看不出错，但能力匹配拿到的不是能力名。类型不齐比缺字段更难治，所以在这里拦。</p>
     */
    private static void requireTextItems(Map<String, Object> raw, String key, String hint, String example) {
        if (!(raw.get(key) instanceof List<?> list)) {
            // 非列表/缺失已由 requireNonEmptyList / requireListIfPresent 报过，这里不重复报
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            Object item = list.get(i);
            if (item instanceof String) {
                continue;
            }
            throw BusinessException.badRequest(
                    key + " 的第 " + (i + 1) + " 项写成了"
                            + (item instanceof Map<?, ?> ? "键值对" : "非文本值")
                            + "（当前读到「" + currentValueText(item) + "」）。" + hint + "：" + example);
        }
    }

    /**
     * 「当前读到的是什么」——要把用户写的原文回显出来，否则他没法自查。
     *
     * <p>映射不用 JSON 形态（{@code {"a":"b"}}）而用 {@code a: b}：文案出现的场景都是
     * "用户把某一行写成了 k: v"，回显成他写的样子，他才认得出是自己那一行。</p>
     */
    private static String currentValueText(Object value) {
        if (value == null) {
            return "空";
        }
        String text;
        if (value instanceof String s) {
            text = s.trim();
        } else if (value instanceof Map<?, ?> map) {
            StringBuilder joined = new StringBuilder();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (joined.length() > 0) {
                    joined.append(", ");
                }
                joined.append(entry.getKey()).append(": ").append(entry.getValue());
            }
            text = joined.toString();
        } else if (value instanceof List<?> list) {
            text = com.bank.aird.common.JsonUtil.toJson(list);
        } else {
            text = String.valueOf(value);
        }
        if (text.isEmpty()) {
            return "空";
        }
        // 只回显前 40 字：文案是单行 toast，太长会被截断/挤爆版面
        return text.length() <= 40 ? text : text.substring(0, 40) + "…";
    }

    // ============================================================
    // 解析实现（窄协议，不是 YAML）
    // ============================================================

    /** 顶层：{@code key: value} / {@code key:} + 缩进块。 */
    private static void parseTopLevel(String[] lines, Map<String, Object> raw) {
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            if (isIgnorable(line)) {
                i++;
                continue;
            }
            if (indentOf(line) > 0) {
                // 顶层多出来的缩进没有归属（上一行不是 key:），忽略
                i++;
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                i++;
                continue;
            }
            String key = line.substring(0, colon).trim();
            String rest = line.substring(colon + 1).trim();
            if (key.isEmpty()) {
                i++;
                continue;
            }
            if (!rest.isEmpty()) {
                raw.put(key, parseInlineValue(rest));
                i++;
                continue;
            }
            // key: 后面什么都没有 → 收集缩进块
            List<String> block = new ArrayList<>();
            int j = i + 1;
            while (j < lines.length) {
                String next = lines[j];
                if (next.trim().isEmpty() || next.trim().startsWith("#")) {
                    j++;
                    continue;
                }
                if (indentOf(next) == 0) {
                    break;
                }
                block.add(next);
                j++;
            }
            raw.put(key, parseBlock(block));
            i = j;
        }
    }

    /** 缩进块 → List（{@code - } 开头）或 Map。 */
    private static Object parseBlock(List<String> block) {
        if (block.isEmpty()) {
            return "";
        }
        if (block.get(0).trim().startsWith("-")) {
            return parseListBlock(block);
        }
        Map<String, String> map = new LinkedHashMap<>();
        for (String line : block) {
            putKeyValue(map, line.trim());
        }
        return map;
    }

    /**
     * 块列表 → List&lt;String&gt; 或 List&lt;Map&lt;String,String&gt;&gt;。
     *
     * <p>判定「这一项是对象」的依据是项文本形如 {@code name: xxx}（冒号前的键无空白）。
     * 用「有没有更深缩进的续行」也能判，但那种写法下
     * {@code - name: test-report} 单独一行会被读成字符串，前端就会把
     * {@code name: test-report} 当产物名显示出来 —— 宁可认成对象。</p>
     */
    private static List<Object> parseListBlock(List<String> block) {
        List<Object> items = new ArrayList<>();
        Map<String, String> currentMap = null;
        int currentItemIndent = -1;
        for (String line : block) {
            String trimmed = line.trim();
            int indent = indentOf(line);
            if (trimmed.startsWith("-")) {
                String itemText = trimmed.substring(1).trim();
                currentItemIndent = indent;
                currentMap = null;
                if (isKeyValue(itemText)) {
                    currentMap = new LinkedHashMap<>();
                    putKeyValue(currentMap, itemText);
                    items.add(currentMap);
                } else {
                    items.add(stripQuotes(itemText));
                }
            } else if (currentMap != null && indent > currentItemIndent) {
                // 更深缩进的 k: v 并进当前项
                putKeyValue(currentMap, trimmed);
            }
            // 其它情况（无归属的续行）忽略：宁可少读一个键，也不要因此把整个包判成非法
        }
        return items;
    }

    private static void putKeyValue(Map<String, String> target, String line) {
        int colon = line.indexOf(':');
        if (colon <= 0) {
            return;
        }
        String key = line.substring(0, colon).trim();
        if (key.isEmpty()) {
            return;
        }
        target.put(key, stripQuotes(line.substring(colon + 1).trim()));
    }

    /** 单行值：{@code [a, b, c]} 是列表，其余是标量。 */
    private static Object parseInlineValue(String rest) {
        if (rest.startsWith("[") && rest.endsWith("]")) {
            List<String> items = new ArrayList<>();
            for (String part : rest.substring(1, rest.length() - 1).split(",")) {
                String item = stripQuotes(part);
                if (!item.isEmpty()) {
                    items.add(item);
                }
            }
            return items;
        }
        return stripQuotes(rest);
    }

    /** 去掉首尾成对的引号（单/双）。 */
    private static String stripQuotes(String text) {
        if (text == null) {
            return "";
        }
        String t = text.trim();
        if (t.length() >= 2) {
            char first = t.charAt(0);
            char last = t.charAt(t.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return t.substring(1, t.length() - 1);
            }
        }
        return t;
    }

    /**
     * 是否是 {@code key: value} 形状 —— 即「列表项是对象」的判定。
     *
     * <p>按 YAML 语义：<b>半角冒号</b>{@code :} 是分隔符，键部分不含空白即视为对象项，
     * 于是 {@code - 断言引擎: 是} 会被读成 {@code {"断言引擎": "是"}}。
     * <b>全角冒号「：」不算分隔符</b>，所以 {@code - 断言引擎：是} 仍是字符串。</p>
     *
     * <p>这个行为是刻意的，不要"修"：对象项是 {@code outputs: - name: x} 的合法写法；
     * 至于「能力名里混进说明文字」这类误用，由 {@code validate} 在元素级拦住
     * （provides/requires/inputs 的元素必须是字符串），而不是靠解析层猜意图。</p>
     */
    private static boolean isKeyValue(String text) {
        int colon = text.indexOf(':');
        if (colon <= 0) {
            return false;
        }
        String key = text.substring(0, colon).trim();
        if (key.isEmpty()) {
            return false;
        }
        for (int i = 0; i < key.length(); i++) {
            if (Character.isWhitespace(key.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isIgnorable(String line) {
        String trimmed = line.trim();
        return trimmed.isEmpty() || trimmed.startsWith("#");
    }

    private static int indentOf(String line) {
        int n = 0;
        while (n < line.length() && (line.charAt(n) == ' ' || line.charAt(n) == '\t')) {
            n++;
        }
        return n;
    }
}
