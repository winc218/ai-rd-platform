package com.bank.aird.enums;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T01 契约：证据等级的<b>词汇底座</b>只允许有一种说法。
 *
 * <p><b>为什么这种"扫源码"的测试值得写</b>：等级与身份锚的每一句话都是对客口径。文案一旦被复制到
 * 第二处，改一处、漏一处，界面就会同时存在两种说法，且没有任何测试会红——本仓已经栽过一次
 * （{@code IDENTITY_CHECK_LABEL} 与 {@code utils/identityClaim.ts} 那份并行真值）。
 * 这条测试的作用就是"让第二份文案写不出来"。</p>
 *
 * <p>同时钉死两条结构性红线：<b>E5 与 A2 本期不可达</b>。它们的枚举值保留只是为了以后不必改枚举，
 * 但解析器必须永远产不出来——"留个口子"最后都会变成界面上一个绿色标签。</p>
 */
class EvidenceVocabularyContractTest {

    /** 26 号文 §4 / §4.2 的成句文案：只许出现在 {@link EvidenceReasonCode} 里。 */
    private static final List<String> PROTECTED_SENTENCES = List.of(
            "报告已绑定到 commit",
            "该报告属于该 commit",
            "提交人自述为",
            "平台执行并产出",
            "提交身份已由平台验证",
            "未取得任何证据");

    private static final Path SRC_MAIN = Path.of("src/main/java/com/bank/aird");

    // ---------- 判据①：枚举规模与顺序 ----------

    @Test
    @DisplayName("EvidenceLevel 恰好 6 档且顺序 E0→E5；IdentityAnchor 恰好 3 档且顺序 A0→A2")
    void enumShapeIsFrozen() {
        assertEquals(6, EvidenceLevel.values().length, "多一档少一档都会让判定阶梯对不上 26 号文");
        assertEquals(EvidenceLevel.E0, EvidenceLevel.values()[0], "values()[0] 必须是 E0（判定自上而下逐档试）");
        assertEquals(EvidenceLevel.E5, EvidenceLevel.values()[5]);

        assertEquals(3, IdentityAnchor.values().length);
        assertEquals(IdentityAnchor.A0, IdentityAnchor.values()[0]);
        assertEquals(IdentityAnchor.A2, IdentityAnchor.values()[2]);
    }

    // ---------- 判据②：每个码都有且只有一句像样的中文 ----------

    @Test
    @DisplayName("每个 reason code / blocker 都有非空中文，且不含 null / 暂无 / TODO 这类占位")
    void everyCodeHasRealText() {
        for (EvidenceReasonCode code : EvidenceReasonCode.values()) {
            String text = code.template();
            assertNotNull(text, code.name() + " 没有文案");
            assertFalse(text.isBlank(), code.name() + " 文案是空白");
            assertFalse(text.contains("null"), code.name() + " 文案含 null：" + text);
            assertFalse(text.contains("暂无"), code.name() + " 文案含「暂无」：" + text);
            assertFalse(text.contains("TODO"), code.name() + " 文案含 TODO：" + text);
            assertTrue(text.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN),
                    code.name() + " 文案必须是中文：" + text);
        }
        for (EvidenceReasonCode.Blocker blocker : EvidenceReasonCode.Blocker.values()) {
            String text = blocker.text();
            assertNotNull(text);
            assertFalse(text.isBlank(), blocker.name() + " 文案是空白");
            assertFalse(text.contains("null"), blocker.name() + " 文案含 null：" + text);
        }
    }

    // ---------- 判据③：成句文案只有一份 ----------

    @Test
    @DisplayName("成句文案只许出现在 EvidenceReasonCode；其余 src/main 出现即判失败")
    void protectedSentencesLiveInOneFileOnly() throws IOException {
        assertTrue(Files.isDirectory(SRC_MAIN), "元断言：找不到源目录 " + SRC_MAIN.toAbsolutePath());

        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(SRC_MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (file.getFileName().toString().equals("EvidenceReasonCode.java")) {
                    continue;
                }
                String text = Files.readString(file, StandardCharsets.UTF_8);
                for (String sentence : PROTECTED_SENTENCES) {
                    if (text.contains(sentence)) {
                        offenders.add(SRC_MAIN.relativize(file) + " 含「" + sentence + "」");
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "这些成句文案只能在 EvidenceReasonCode.java 里（唯一真值），实际出现在：" + offenders);
    }

    // ---------- 判据④：E5 / A2 结构上不可达 ----------

    @Test
    @DisplayName("E5 与 A2 本期不可达；且没有任何 switch 把 E5/A2 映射成可展示的达标态")
    void unreachableLevelsStayUnreachable() throws IOException {
        assertFalse(EvidenceLevel.E5.reachableInThisRelease(), "平台不执行测试：E5 必须恒不可达");
        assertFalse(IdentityAnchor.A2.reachableInThisRelease(), "本期无 GPG/签发凭据：A2 必须恒不可达");
        for (EvidenceLevel level : EvidenceLevel.values()) {
            if (level != EvidenceLevel.E5) {
                assertTrue(level.reachableInThisRelease(), level + " 应可达（本期可达上限是 E2，但枚举本身可达）");
            }
        }

        // 结构性检查：除枚举定义文件外，不许出现 `case E5` / `case A2`（一旦有人按档位 switch 并给出展示态，
        // 就意味着"某条路径可能产出 E5/A2"）。
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(SRC_MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String name = file.getFileName().toString();
                if (name.equals("EvidenceReasonCode.java")) {
                    continue; // 本文件用 switch 返回文案，但不产出档位
                }
                String text = Files.readString(file, StandardCharsets.UTF_8);
                if (text.contains("case E5") || text.contains("case A2")) {
                    offenders.add(SRC_MAIN.relativize(file).toString());
                }
            }
        }
        assertTrue(offenders.isEmpty(), "不许按 E5/A2 分支处理（本期不可达）：" + offenders);
    }

    // ---------- T02 判据①：判定器的构造器里不许出现 I/O 依赖 ----------

    @Test
    @DisplayName("EvidenceLevelResolver 的构造器参数里不许有 Repository / Client（编译期层面的零 I/O）")
    void resolverHasNoIoDependencies() {
        Class<?> resolver;
        try {
            resolver = Class.forName("com.bank.aird.service.evidence.EvidenceLevelResolver");
        } catch (ClassNotFoundException e) {
            throw new AssertionError("找不到 EvidenceLevelResolver", e);
        }
        var constructors = resolver.getConstructors();
        assertTrue(constructors.length > 0, "判定器应有公开构造器");
        for (var ctor : constructors) {
            for (Class<?> type : ctor.getParameterTypes()) {
                String name = type.getSimpleName();
                assertFalse(name.endsWith("Repository") || name.endsWith("ApiClient")
                                || name.endsWith("ArchiveReader") || name.endsWith("Service"),
                        "判定器不许依赖 I/O 组件，实际构造参数含：" + type.getName());
            }
        }
    }

    // ---------- 判据⑤：平台能说的句子不许编数字 ----------

    @Test
    @DisplayName("E2 在「数未知但可推导」时不许输出问号或假数字")
    void levelStatementNeverFabricatesCount() {
        String withCount = EvidenceReasonCode.levelStatement(EvidenceLevel.E2, 6);
        assertTrue(withCount.contains("6"), "有数就说数：" + withCount);

        String withoutCount = EvidenceReasonCode.levelStatement(EvidenceLevel.E2, null);
        assertFalse(withoutCount.contains("?"), "不许用问号占位（读起来像没做完）：" + withoutCount);
        assertTrue(withoutCount.contains("未单独记录"), "要写明「未单独记录，由回查通过推导」：" + withoutCount);

        for (EvidenceLevel level : EvidenceLevel.values()) {
            String statement = EvidenceReasonCode.levelStatement(level, null);
            assertFalse(statement.isBlank(), level + " 没有「平台能说」的句子");
        }
        for (IdentityAnchor anchor : IdentityAnchor.values()) {
            String statement = EvidenceReasonCode.anchorStatement(anchor, "张三 / zhang@abc-bank.com");
            assertFalse(statement.isBlank(), anchor + " 没有「界面必须写」的句子");
        }
        assertTrue(EvidenceReasonCode.anchorStatement(IdentityAnchor.A1, "张三 / zhang@abc-bank.com").contains("自述"),
                "A1 的文案必须带「自述」二字——不带就会被读成平台验证过");
    }
}
