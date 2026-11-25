package com.bank.aird.support;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 文案「本身成立吗」的判据——补整句 {@code equals} 的内容级盲区。
 *
 * <p><b>它解决什么问题</b>：用户可见的整句文案习惯用 {@code assertEquals("整句", actual)} 钉住，
 * 但那条断言只证明「两边写的一样」，<b>不证明这句话是句话</b>。最典型的一种失效：
 * 源文件编码被改成 GBK（或 IDE 另存），编译按 UTF-8 读 → 生产代码与测试里的同一句话
 * 被<b>同样地</b>读成乱码 → {@code equals} 照样绿，用户看到的是「锟斤拷」。
 * 断言越严格，这种"两边一起错"的盲区越大。</p>
 *
 * <p><b>判据为什么不是"再写一遍期望值"</b>：只要期望值仍是源码里的字面量，就还是同一条路。
 * 这里改成对<b>字符集本身</b>下判断——一句正常的中文提示，其非 ASCII 字符只会落在
 * 中文/中文标点/全角符号/常用通用标点（破折号、引号、省略号、①②③、→）这几个区块。
 * 乱码字符（{@code æ}、{@code ï¿½}、U+FFFD）落在区块之外，与"期望值写的是什么"无关。</p>
 *
 * <p><b>它拦不住什么（必须写明，否则会被当成比实际更强的判据）</b>：
 * <ul>
 *   <li>用词错误但字符集正常（把「已验证」写成「已认证」）——那要靠 {@code equals} 与评审；</li>
 *   <li>整段被替换成正字但语义相反的句子——同上；</li>
 *   <li>只有 ASCII 的句子（英文/代码）——本工具对纯 ASCII 不做语义判断。</li>
 * </ul>
 * 换言之：{@code equals} 守"是不是这一句"，本工具守"这是不是一句话"。两者不互相替代。</p>
 */
public final class TextInvariants {

    private TextInvariants() {
    }

    /**
     * 断言这是一句人能读的中文/中英混排文案（只判字符集，不判句末）。
     *
     * @param text 待判文案（可为 null，null 视为失败——"没有文案"不该静默通过）
     * @param what 出问题时报的字段名，例如「关闭态 OK hint」
     */
    public static void assertReadable(String text, String what) {
        assertNotNull(text, what + " 不能为 null（缺文案不该静默通过）");
        if (text.isBlank()) {
            fail(what + " 是空白文案");
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int cp = text.codePointAt(i);
            if (Character.isHighSurrogate(c)) {
                // 合法代理对：交给下面的区块判断（表情等不在白名单内，会被拦）
                i++;
            }
            if (cp == 0xFFFD) {
                fail(what + " 含替换字符 U+FFFD（第 " + i + " 位）——源文件编码与编译编码不一致的典型症状："
                        + text);
            }
            if (Character.isISOControl(cp)) {
                fail(what + " 含控制字符 U+" + Integer.toHexString(cp).toUpperCase()
                        + "（第 " + i + " 位）：" + text);
            }
            if (cp <= 0x7E) {
                continue;   // 可打印 ASCII
            }
            if (!inAllowedBlock(cp)) {
                fail(what + " 第 " + i + " 位是「" + new String(Character.toChars(cp)) + "」(U+"
                        + Integer.toHexString(cp).toUpperCase() + ")，不在中文文案允许的字符区块内。"
                        + "常见原因是该文件被另存为 GBK/ANSI 后按 UTF-8 编译——此时生产代码与测试里的"
                        + "期望值会一起变成乱码，equals 仍然绿。原文：" + text);
            }
        }
    }

    /**
     * {@link #assertReadable} + 「句末必须有终止符」。
     *
     * <p>只给<b>契约上是整句</b>的文案用（例如 tooltip、导出报告列）。不要给短消息用：
     * 「模型服务异常（HTTP 503），已自动重试仍失败」这类提示本来就不带句号，
     * 强加终止符会造出假失败——判据一旦开始误报，就会被下一个人删掉。</p>
     */
    public static void assertReadableSentence(String text, String what) {
        assertReadable(text, what);
        char last = text.charAt(text.length() - 1);
        if ("。！？".indexOf(last) < 0 && last != '）' && last != ')') {
            fail(what + " 没有句末终止符（。！？或右括号），疑似拼接少了一半：" + text);
        }
    }

    private static boolean inAllowedBlock(int cp) {
        return (cp >= 0x4E00 && cp <= 0x9FFF)        // CJK 统一表意文字
                || (cp >= 0x3400 && cp <= 0x4DBF)    // CJK 扩展 A
                || (cp >= 0x3000 && cp <= 0x303F)    // 中文标点：。、；：「」『』
                || (cp >= 0xFF01 && cp <= 0xFF60)    // 全角 ASCII：（），！？
                || (cp >= 0xFFE0 && cp <= 0xFFE6)    // 全角 ￥ 等
                || (cp >= 0x2000 && cp <= 0x206F)    // 通用标点：— – … ‘ ’ “ ”
                || (cp >= 0x2460 && cp <= 0x24FF)    // ①②③ ⑬ 等圈号
                || (cp >= 0x2190 && cp <= 0x21FF);   // 箭头 → ← ↑ ↓
    }
}
