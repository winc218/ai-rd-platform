package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PathNorm}：仓库内路径的<b>唯一</b>归一化口径。
 *
 * <p><b>为什么这个纯函数值得单独钉</b>：导出侧要"挡"（穿越路径写进 zip 会跑到工作目录之外），
 * 对账侧要"比"（一个诡异路径不该让整次回查炸掉）。两套 {@code replace('\\','/')} 迟早分叉，
 * 分叉的症状是"平台说这几个文件不在核对范围，人却在包里找不到它们"——属于最难查的一类错。
 * 所以这里同时钉两件事：<b>两种语义确实分开</b>、<b>归一化结果确实一致</b>。</p>
 */
class PathNormTest {

    @Test
    @DisplayName("① 归一化：反斜杠、空白、开头的 ./ 都收敛到同一形状")
    void normalizesSlashesWhitespaceAndDotPrefix() {
        assertEquals("a/b/C.java", PathNorm.of("a\\b\\C.java"));
        assertEquals("a/b/C.java", PathNorm.of("  a/b/C.java  "));
        assertEquals("a/b/C.java", PathNorm.of("./a/b/C.java"));
        assertEquals("a/b/C.java", PathNorm.of(".\\a\\b/C.java"), "开头的 .\\ 也要去掉");
        // `.//a/b` 去掉 "./" 之后剩 `/a/b`——看起来像绝对路径。**保守判成不安全**是刻意的：
        // 这种写法在正常产物里不会出现，与其猜它想表达什么，不如让导出侧挡下来（对账侧照旧只做字符串比对）。
        assertEquals("/a/b/C.java", PathNorm.of(".//a/b/C.java"));
        assertTrue(PathNorm.isUnsafe(PathNorm.of(".//a/b/C.java")));
    }

    @Test
    @DisplayName("② null 与空串各是各的：null 入参返回 null，空串返回空串")
    void nullAndBlankAreDistinct() {
        assertNull(PathNorm.of(null), "null = 没有路径，调用方要能区分它和空路径");
        assertEquals("", PathNorm.of(""));
        assertEquals("", PathNorm.of("   "));
    }

    @Test
    @DisplayName("③ 大小写不折叠、不做语义折叠：git 那边就是两个文件，猜错会隐藏真实差异")
    void doesNotFoldCaseOrDotDotSegments() {
        assertEquals("Foo.java", PathNorm.of("Foo.java"));
        assertFalse("Foo.java".equals(PathNorm.of("foo.java")), "大小写敏感：不合并");
        assertEquals("a/../b", PathNorm.of("a/../b"), "不折叠 a/../b——折叠会把穿越路径洗白");
    }

    @Test
    @DisplayName("④ 段内含 .. 子串是合法名字（v1..2 / a..b），不许当成穿越")
    void doubleDotInsideSegmentIsLegal() {
        assertEquals("docs/v1..2/readme.md", PathNorm.checked("docs/v1..2/readme.md"));
        assertEquals("a..b/X.java", PathNorm.checked("a..b/X.java"));
        assertFalse(PathNorm.isUnsafe("docs/v1..2/readme.md"));
        assertFalse(PathNorm.isUnsafe("a..b/X.java"));
    }

    @Test
    @DisplayName("⑤ checked 会抛（导出侧），of 不抛（比对侧）——两种语义必须分开")
    void checkedThrowsWhileOfDoesNot() {
        // of：拿去比对，不炸
        assertEquals("../evil.txt", PathNorm.of("../evil.txt"));
        assertTrue(PathNorm.isUnsafe("../evil.txt"));

        // checked：拿去写 zip，必须挡
        BusinessException e = assertThrows(BusinessException.class, () -> PathNorm.checked("../evil.txt"));
        assertEquals(409, e.getCode());

        assertThrows(BusinessException.class, () -> PathNorm.checked("/etc/passwd"), "绝对路径也要挡");
        assertThrows(BusinessException.class, () -> PathNorm.checked("a/../../b"));
        assertThrows(BusinessException.class, () -> PathNorm.checked("   "), "空路径挡");
        assertThrows(BusinessException.class, () -> PathNorm.checked(null));
    }

    @Test
    @DisplayName("⑦ 任一段含冒号即不安全：盘符、NTFS 备用流、Windows 解压器会拒绝的名字")
    void colonAnywhereIsUnsafe() {
        // 盘符：zip entry 会变成 files/C:/x/A.java
        assertTrue(PathNorm.isUnsafe("C:/x/A.java"));
        assertThrows(BusinessException.class, () -> PathNorm.checked("C:/x/A.java"),
                "checked() 是写进 zip 的最后一道闸，不许依赖上游还记得挡盘符");
        // NTFS 备用流：解到 Windows 上不是普通文件
        assertTrue(PathNorm.isUnsafe("a.txt::$DATA"));
        assertThrows(BusinessException.class, () -> PathNorm.checked("a.txt::$DATA"));
        // 普通名字不受影响
        assertFalse(PathNorm.isUnsafe("a/b/C.java"));
        assertEquals("docs/v1..2/x.md", PathNorm.checked("docs/v1..2/x.md"));
    }

    @Test
    @DisplayName("⑥ 同一个输入，checked 与 of 的归一化结果一致（口径同源，不许分叉）")
    void checkedAndOfShareTheSameNormalization() {
        for (String raw : new String[] {"a/b/C.java", ".\\a\\b\\C.java", "  a//b/C.java  ", "docs/v1..2/x.md"}) {
            assertEquals(PathNorm.of(raw), PathNorm.checked(raw),
                    "两套归一化分叉的后果是「平台说包外，人在包里找不到」：" + raw);
        }
    }
}
