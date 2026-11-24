package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;

import java.util.Arrays;
import java.util.List;

/**
 * 仓库内路径的<b>唯一</b>归一化口径。
 *
 * <h3>为什么要抽成一个类</h3>
 * <p>导出侧（{@code PatchBundleService.safePath}）和对账侧（{@code GeneratedContentVerifier} 的差额计算）
 * 必须用<b>同一把尺子</b>判断"这两个字符串是不是同一个文件"。两套 {@code replace('\\','/')} 迟早分叉，
 * 而分叉的症状是"平台说这几个文件不在核对范围，人却在包里找不到它们"——最难查的一类错。</p>
 *
 * <h3>两种语义显式分开</h3>
 * <ul>
 *   <li>{@link #of(String)}：<b>不抛</b>。比对侧用——一个诡异路径不该让整次回查炸掉，
 *       它只要被判成"与包内任何一个都不同"就够了；</li>
 *   <li>{@link #checked(String)}：<b>会抛</b>（409）。导出侧用——要把文件写进 zip，
 *       穿越路径会写到工作目录之外，必须挡住。</li>
 * </ul>
 *
 * <p>两者共用 {@link #of(String)} 做归一化，所以"挡"与"比"永远在同一个口径上。</p>
 */
public final class PathNorm {

    private PathNorm() {
    }

    /**
     * 归一化：反斜杠转正斜杠、去首尾空白、反复去掉开头的 {@code ./}。
     *
     * <p><b>去首尾空白是刻意为之</b>：git 里前后带空格的路径合法但极罕见，而产物路径里出现
     * 首尾空格几乎一定是模型多吐了一个空格。这里按"去掉"处理，不是 bug，别改回去。</p>
     *
     * <p><b>不做的事</b>：不折叠 {@code a/../b}（那需要判断语义，且折叠会把穿越路径洗白）、
     * 不改大小写（git 在大小写敏感文件系统上 {@code Foo.java} 与 {@code foo.java} 就是两个文件，
     * 猜错了会隐藏真实差异）。</p>
     *
     * @param raw 原始路径（可空）
     * @return 归一化结果；{@code null} 入参返回 {@code null}（"没有路径"与"空路径"不是一回事）
     */
    public static String of(String raw) {
        if (raw == null) {
            return null;
        }
        String p = raw.replace('\\', '/').trim();
        while (p.startsWith("./")) {
            p = p.substring(2);
        }
        return p;
    }

    /**
     * 归一化 + 安全校验（<b>会抛</b>）。给"要把这个路径写进 zip"的调用方。
     *
     * @param raw 原始路径
     * @return 归一化后的安全路径
     * @throws BusinessException 409：路径为空 / 绝对路径 / 含 {@code ..} 段
     */
    public static String checked(String raw) {
        String p = of(raw);
        if (p == null || p.isBlank()) {
            throw BusinessException.conflict("产物路径为空，无法导出");
        }
        if (isUnsafe(p)) {
            throw BusinessException.conflict("产物路径不可信（" + raw + "），拒绝写入补丁包");
        }
        return p;
    }

    /**
     * 归一化后的路径是否不安全（绝对路径，或含一个恰好等于 {@code ..} 的段）。
     *
     * <p><b>按段判，不按子串</b>：{@code docs/v1..2/readme.md}、{@code a..b/X.java} 是合法文件名，
     * 子串判会把它们整包 409 并说"路径不可信"——那是在冤枉一个正常路径。</p>
     *
     * @param normalized 已归一化的路径（{@link #of} 的结果）
     * @return true = 不安全
     */
    public static boolean isUnsafe(String normalized) {
        if (normalized == null || normalized.isBlank()) {
            return true;
        }
        if (normalized.startsWith("/")) {
            return true;
        }
        List<String> segments = Arrays.asList(normalized.split("/", -1));
        if (segments.contains("..")) {
            return true;
        }
        // 任一段含冒号即不安全：一条判断同时盖住三种东西——
        //   ① 盘符（C:/x/A.java，zip entry 会变成 files/C:/x/A.java）；
        //   ② NTFS 备用流（a.txt::$DATA，解到 Windows 上不是普通文件）；
        //   ③ Windows 解压器会拒绝、或会造出意外的其它名字。
        // 上游 ModelFilePathGate 今天已经挡了盘符，但 checked() 是写进 zip 的最后一道闸，
        // 它的正确性不该依赖"上游还记得挡"。
        for (String segment : segments) {
            if (segment.indexOf(':') >= 0) {
                return true;
            }
        }
        return false;
    }
}
