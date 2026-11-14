package com.bank.aird.infra;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模型产物路径闸门：{@link ModelFilePathGate} 的判定表。
 *
 * <p><b>为什么需要这道闸门</b>：模型返回的 {@code files[]} 里 {@code fileName} 可能缺失，
 * {@code SkillOutputAdapter} 会补成 {@code unknown-<i>}。那个名字让「落库」成立，
 * 但<b>绝不能拿去提交仓库</b>——它会把文件写到仓库根目录下一个叫 {@code unknown-0} 的地方，
 * 或者更糟，被当成相对路径穿越出去。</p>
 *
 * <p><b>为什么任一文件不合格就整批阻断，而不是「可信的先提交」</b>：一个特性的
 * Service + Controller + 测试互相引用，提交一半必然编译不过；而且用户看到的是
 * 「部分成功」，比「失败」更难判断。原子单位是一次提交（任务），不是文件。</p>
 *
 * <p><b>不做的判定</b>（刻意保留，避免误伤合法产物）：不要求 {@code src/main/java/} 前缀、
 * 不限定扩展名——模型合法地会改 {@code pom.xml}、迁移 {@code *.sql}、{@code application.yml}。</p>
 */
class ModelFilePathGateTest {

    // ---------- 拒绝：不可信路径 ----------

    @ParameterizedTest
    @ValueSource(strings = {
            "unknown-0",            // 适配器兜底出来的占位名
            "unknown-12",
            "",                     // 空白
            "   ",
            "/abs/path/Foo.java",   // 绝对路径
            "C:\\x\\Foo.java",      // Windows 盘符（反斜杠归一后仍是 C:/x）
            "c:/x/Foo.java",
            "//server/share/Foo.java", // UNC
            "../etc/passwd",        // 穿越
            "a/./b/Foo.java",       // 当前目录段
            "a/../../b/Foo.java",
    })
    void 拒绝不可信路径(String raw) {
        ModelFilePathGate.Verdict v = ModelFilePathGate.validate(List.of(
                new ModelFilePathGate.GateFile(raw, "class X {}", "create")));

        assertTrue(v.blocked(), "不可信路径必须阻断整批，实际被判为通过：" + raw);
        assertFalse(v.rejected().isEmpty(), "被拒的路径要留下记录，供页面展示原因：" + raw);
    }

    @Test
    void 拒绝含控制字符的路径() {
        ModelFilePathGate.Verdict v = ModelFilePathGate.validate(List.of(
                new ModelFilePathGate.GateFile("a\u0000b.java", "x", "create")));

        assertTrue(v.blocked(), "含 NUL 的路径必须拒——它在文件系统 API 里会截断字符串");
        assertTrue(v.rejected().get(0).reason().contains("控制字符"),
                "原因要说清是控制字符，实际：" + v.rejected().get(0).reason());
    }

    // ---------- 接受：可信路径 ----------

    @ParameterizedTest
    @ValueSource(strings = {
            "src/main/java/com/bank/x/Foo.java",
            "pom.xml",                 // 不改前缀要求：模型会合法地改构建文件
            "db/migration/V30.sql",
            "src/main/resources/application.yml",
            "a/b/c/Foo.java",
            "a\\b\\Foo.java",          // 反斜杠归一为 / 后合法（不拒，只归一）
    })
    void 接受可信路径(String raw) {
        ModelFilePathGate.Verdict v = ModelFilePathGate.validate(List.of(
                new ModelFilePathGate.GateFile(raw, "content", "create")));

        assertFalse(v.blocked(), "合法路径不该被拦：" + raw + "，原因：" + reasons(v));
        assertEquals(1, v.accepted().size());
        assertTrue(v.rejected().isEmpty());
    }

    @Test
    void 反斜杠归一为斜杠() {
        ModelFilePathGate.Verdict v = ModelFilePathGate.validate(List.of(
                new ModelFilePathGate.GateFile("src\\main\\java\\A.java", "x", "create")));

        assertFalse(v.blocked());
        assertEquals("src/main/java/A.java", v.accepted().get(0).path(),
                "归一后的路径要回写到 accepted，否则落库与提交仍会拿到反斜杠版本");
    }

    // ---------- 同类冲突 ----------

    @Test
    void 重复路径拒() {
        ModelFilePathGate.Verdict v = ModelFilePathGate.validate(List.of(
                new ModelFilePathGate.GateFile("src/A.java", "v1", "create"),
                new ModelFilePathGate.GateFile("src/A.java", "v2", "modify")));

        assertTrue(v.blocked(), "同批两个文件写同一路径，必然有一个会被覆盖——必须阻断");
        assertEquals(1, v.rejected().size(), "后出现的那条被拒");
        assertTrue(v.rejected().get(0).reason().contains("重复"),
                "原因要点明重复，实际：" + v.rejected().get(0).reason());
    }

    @Test
    void 归一后重复也算重复() {
        ModelFilePathGate.Verdict v = ModelFilePathGate.validate(List.of(
                new ModelFilePathGate.GateFile("src/A.java", "v1", "create"),
                new ModelFilePathGate.GateFile("src\\A.java", "v2", "modify")));

        assertTrue(v.blocked(), "反斜杠归一后与已有路径相同，同样必须在提交前发现");
    }

    // ---------- 长度与空 ----------

    @Test
    void 超256字符拒() {
        String longPath = "a/" + "b".repeat(260) + "/Foo.java";
        assertTrue(longPath.length() > 256);

        ModelFilePathGate.Verdict v = ModelFilePathGate.validate(List.of(
                new ModelFilePathGate.GateFile(longPath, "x", "create")));

        assertTrue(v.blocked());
        assertTrue(v.rejected().get(0).reason().contains("过长"),
                "原因要说清长度问题，实际：" + v.rejected().get(0).reason());
    }

    @Test
    void 恰好256字符接受() {
        String path = "a/" + "b".repeat(254);
        assertEquals(256, path.length());

        ModelFilePathGate.Verdict v = ModelFilePathGate.validate(List.of(
                new ModelFilePathGate.GateFile(path, "x", "create")));

        assertFalse(v.blocked(), "边界值 256 应当放行（规则是「≤ 256」）");
    }

    @Test
    void 空列表阻断() {
        ModelFilePathGate.Verdict v = ModelFilePathGate.validate(List.of());

        assertTrue(v.blocked(), "模型返回空 files[] 时不能当成「没什么要提交的」——那是失败，不是空操作");
    }

    @Test
    void null列表阻断() {
        assertTrue(ModelFilePathGate.validate(null).blocked());
    }

    // ---------- 混批：一个不合格整批阻断 ----------

    @Test
    void 十个文件里有一个占位名时整批阻断() {
        List<ModelFilePathGate.GateFile> files = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            files.add(new ModelFilePathGate.GateFile("src/main/java/A" + i + ".java", "x", "create"));
        }
        files.add(new ModelFilePathGate.GateFile("unknown-0", "x", "create"));

        ModelFilePathGate.Verdict v = ModelFilePathGate.validate(files);

        assertTrue(v.blocked(), "十个里有一个不可信就必须整批阻断，不做「可信的先提交」");
        assertEquals(1, v.rejected().size(), "被拒的只有那一个，其余九个仍是 accepted");
        assertEquals(9, v.accepted().size(),
                "accepted 要如实保留可信的那九个，页面才能告诉用户「这九个没问题、问题出在这个」");
    }

    // ---------- 原因文案：给人看的，能落到页面上 ----------

    @Test
    void 每条拒绝原因都是中文人话并可展示() {
        List<ModelFilePathGate.GateFile> files = List.of(
                new ModelFilePathGate.GateFile("unknown-0", "x", "create"),
                new ModelFilePathGate.GateFile("../etc/passwd", "x", "create"),
                new ModelFilePathGate.GateFile("/abs/Foo.java", "x", "create"),
                new ModelFilePathGate.GateFile("a/./b.java", "x", "create"));

        ModelFilePathGate.Verdict v = ModelFilePathGate.validate(files);

        assertEquals(4, v.rejected().size());
        for (ModelFilePathGate.Rejection r : v.rejected()) {
            assertFalse(r.reason() == null || r.reason().isBlank(),
                    "拒绝必须带原因：" + r.rawPath());
            assertTrue(r.reason().codePoints().anyMatch(cp -> cp >= 0x4E00 && cp <= 0x9FFF),
                    "原因要写成中文，这段文案会直接出现在页面上：" + r.reason());
            assertFalse(r.reason().contains("null"),
                    "原因里不该出现 Java 的 null 字样：" + r.reason());
        }
    }

    @Test
    void 拒绝记录保留原始路径() {
        ModelFilePathGate.Verdict v = ModelFilePathGate.validate(List.of(
                new ModelFilePathGate.GateFile("unknown-7", "x", "create")));

        assertEquals("unknown-7", v.rejected().get(0).rawPath(),
                "要保留模型给的原始名字，用户才能认出是哪个文件出问题");
    }

    // ---------- 内容与动作不参与路径判定 ----------

    @Test
    void 内容为空不阻断因为这不是路径问题() {
        ModelFilePathGate.Verdict v = ModelFilePathGate.validate(List.of(
                new ModelFilePathGate.GateFile("src/A.java", null, "create")));

        assertFalse(v.blocked(), "空内容不是路径闸门的职责——它只管路径可信与否");
    }

    @Test
    void 动作未知不阻断因为提交层另有处置() {
        ModelFilePathGate.Verdict v = ModelFilePathGate.validate(List.of(
                new ModelFilePathGate.GateFile("src/A.java", "x", "whatever")));

        assertFalse(v.blocked(), "changeType 的处置在 CommitFileActions，本闸门不重复判断");
    }

    private String reasons(ModelFilePathGate.Verdict v) {
        StringBuilder sb = new StringBuilder();
        v.rejected().forEach(r -> sb.append(r.rawPath()).append(" → ").append(r.reason()).append("; "));
        return sb.toString();
    }
}
