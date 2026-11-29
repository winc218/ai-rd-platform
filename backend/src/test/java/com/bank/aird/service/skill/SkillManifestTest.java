package com.bank.aird.service.skill;

import com.bank.aird.common.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SkillManifest} 纯解析 + 校验单测（不起 Spring，秒级）。
 *
 * <p><b>为什么这一层要单独测</b>：清单解析是「上传时拦住」和「详情页看得见」的唯一共同地基。
 * 它一旦把 {@code provides:} 后面的块列表读成 {@code null}，两种事故会同时发生且都不报错：
 * 上传时把合法包判成缺失（用户被 400 劝退），或者详情页显示「未声明清单」（其实声明了）。
 * 这类错只靠 @SpringBootTest 端到端是看不清根因的，所以解析规则逐条钉死。</p>
 *
 * <p><b>为什么错误文案也要断言</b>：400 只说「格式不对」没有用——上传界面是纯文本框，
 * 用户不知道 front-matter 长什么样。文案里必须带一个**能直接抄的写法**，否则用户唯一的
 * 出路是去翻别人的 SKILL.md。而且这段文案最终显示在全局 toast（{@code message.error}）里，
 * <b>多行会被压成一片、3 秒后消失</b>，所以断言里有一条硬约束：
 * <b>message 不得含换行</b>——示例必须写成行内列表（{@code provides: [a, b]}）。
 */
class SkillManifestTest {

    /** 包一层 front-matter，正文随便写（正文不参与解析）。 */
    private static String md(String frontMatter) {
        return "---\n" + frontMatter + "\n---\n\n# 角色\n你是测试技能。\n";
    }

    /** 合法清单的最小骨架（各用例在此基础上增删）。 */
    private static final String VALID =
            "name: 样例技能\n"
                    + "stage: CODE_GENERATE\n"
                    + "version: 1.0.0\n"
                    + "provides:\n"
                    + "  - 断言引擎\n"
                    + "  - 用例生成\n"
                    + "outputs:\n"
                    + "  - name: test-report\n"
                    + "    type: markdown\n";

    // ------------------------------------------------------------
    // 解析：块列表
    // ------------------------------------------------------------

    @Test
    @DisplayName("块列表：provides 下两行 `- xxx` 解析成 2 项")
    void parsesBlockList() {
        SkillManifest m = SkillManifest.parse(md("provides:\n  - 断言引擎\n  - 用例生成"));

        Object provides = m.raw().get("provides");
        List<?> list = assertInstanceOf(List.class, provides, "provides 必须解析成列表");
        assertEquals(2, list.size(), "两行 `- ` 必须解析成两项，实际：" + list);
        assertEquals("断言引擎", list.get(0));
        assertEquals("用例生成", list.get(1));
        assertTrue(m.hasKey("provides"), "hasKey 必须能看见 provides");
    }

    @Test
    @DisplayName("行内列表：requires: [git, maven] 解析成 2 项")
    void parsesInlineList() {
        SkillManifest m = SkillManifest.parse(md("requires: [git, maven]"));

        Object requires = m.raw().get("requires");
        List<?> list = assertInstanceOf(List.class, requires, "行内列表必须解析成列表");
        assertEquals(List.of("git", "maven"), list);
    }

    @Test
    @DisplayName("嵌套：outputs 的 `- name: x` + 更深缩进的 `type: y` 解析成 Map")
    void parsesNestedMapItem() {
        SkillManifest m = SkillManifest.parse(
                md("outputs:\n  - name: test-report\n    type: markdown"));

        List<?> outputs = assertInstanceOf(List.class, m.raw().get("outputs"));
        assertEquals(1, outputs.size());
        Map<?, ?> item = assertInstanceOf(Map.class, outputs.get(0), "带 k: v 的列表项必须是映射");
        assertEquals("test-report", item.get("name"));
        assertEquals("markdown", item.get("type"), "续行的 k: v 必须并进同一个映射");
    }

    @Test
    @DisplayName("标量：引号被剥掉，scalar() 取到纯文本；非标量键 scalar() 返回 null")
    void parsesScalars() {
        SkillManifest m = SkillManifest.parse(md(VALID));

        assertEquals("样例技能", m.scalar("name"));
        assertEquals("CODE_GENERATE", m.scalar("stage"));
        assertEquals("1.0.0", m.scalar("version"));
        assertEquals(null, m.scalar("provides"), "列表不是标量，scalar() 必须返回 null 而不是 toString");
        assertFalse(m.hasKey("description"));
    }

    @Test
    @DisplayName("无 front-matter：raw() 为空 map（正文里的 key: value 不许被当成清单）")
    void noFrontMatterYieldsEmptyRaw() {
        SkillManifest m = SkillManifest.parse("# 角色\nprovides: 这是正文不是清单\n");

        assertTrue(m.raw().isEmpty(), "没有 --- 包裹时不许解析出任何键，实际：" + m.raw());
        assertFalse(m.hasKey("provides"));
    }

    @Test
    @DisplayName("UTF-8 BOM：Windows 存的文件也必须解析出清单（否则合法包被 400）")
    void utf8BomIsTolerated() {
        // 记事本 / VS Code「UTF-8 with BOM」都会在文件最前面加一个看不见的 \uFEFF。
        // 不剥的话 text 不以 --- 开头 → raw 为空 → 用户明明写了清单却被告知「缺少必填项 provides」。
        SkillManifest m = SkillManifest.parse(
                "\uFEFF" + md("provides:\n  - 断言引擎\n  - 用例生成\noutputs: [测试报告(markdown)]"));

        List<?> provides = assertInstanceOf(List.class, m.raw().get("provides"),
                "BOM 之后的 front-matter 必须正常解析，实际 raw：" + m.raw());
        assertEquals(2, provides.size());
        assertEquals("断言引擎", provides.get(0));

        // 而且必须能过校验（这才是"合法包不被拒"的完整证据）
        SkillManifest.validate(m);
    }

    @Test
    @DisplayName("UTF-8 BOM + CRLF：两个 Windows 特征叠加也要解析出来")
    void utf8BomWithCrlfIsTolerated() {
        SkillManifest m = SkillManifest.parse(
                "\uFEFF---\r\nprovides: [断言引擎]\r\noutputs: [测试报告(markdown)]\r\n---\r\n\r\n# 角色\r\n");

        assertEquals(List.of("断言引擎"), m.raw().get("provides"));
        SkillManifest.validate(m);
    }

    // ------------------------------------------------------------
    // 校验：必填
    // ------------------------------------------------------------

    /**
     * 400 文案的三条公共红线（每个拒绝用例都过一遍）。
     *
     * @param e 抛出的业务异常
     * @param key 应点名的键
     * @param inlineExample 应当出现在文案里的行内写法（如 {@code provides: [}）
     */
    private static void assertSingleLineHint(BusinessException e, String key, String inlineExample) {
        assertEquals(400, e.getCode(), "缺清单是用户输入问题，必须是 400 而不是 500/409");
        assertNotNull(e.getMessage());
        assertTrue(e.getMessage().contains(key),
                "文案必须点出问题键是 " + key + "，实际：" + e.getMessage());
        assertTrue(e.getMessage().contains(inlineExample),
                "文案必须带一个能直接抄的行内写法（" + inlineExample + "），实际：" + e.getMessage());
        assertFalse(e.getMessage().contains("\n"),
                "文案必须单行：多行在全局 message.error 里会被压成一片，用户抄不到。实际："
                        + e.getMessage());
    }

    @Test
    @DisplayName("校验：缺 provides → 400，文案单行、含键名与行内写法")
    void missingProvidesIsRejected() {
        SkillManifest m = SkillManifest.parse(md("outputs:\n  - name: test-report\n    type: markdown"));

        BusinessException e = assertThrows(BusinessException.class, () -> SkillManifest.validate(m));
        assertSingleLineHint(e, "provides", "provides: [");
    }

    @Test
    @DisplayName("校验：provides 写成单行文本 → 400，文案含键名与「列表」，并回显读到的内容")
    void nonListProvidesIsRejected() {
        SkillManifest m = SkillManifest.parse(
                md("provides: 需求解析\noutputs:\n  - name: test-report\n    type: markdown"));

        BusinessException e = assertThrows(BusinessException.class, () -> SkillManifest.validate(m));
        assertSingleLineHint(e, "provides", "provides: [");
        assertTrue(e.getMessage().contains("列表"),
                "文案必须说清要写成列表，实际：" + e.getMessage());
        assertTrue(e.getMessage().contains("需求解析"),
                "文案必须回显「当前读到」的原文（否则用户没法自查读到了什么），实际：" + e.getMessage());
    }

    @Test
    @DisplayName("校验：provides: [] 空列表 → 400（最像「填了」的假数据也要拦）")
    void emptyProvidesIsRejected() {
        SkillManifest m = SkillManifest.parse(
                md("provides: []\noutputs:\n  - name: test-report\n    type: markdown"));

        BusinessException e = assertThrows(BusinessException.class, () -> SkillManifest.validate(m));
        assertSingleLineHint(e, "provides", "provides: [");
    }

    @Test
    @DisplayName("校验：缺 outputs（provides 齐全）→ 400，文案含 outputs")
    void missingOutputsIsRejected() {
        SkillManifest m = SkillManifest.parse(md("provides:\n  - 断言引擎"));

        BusinessException e = assertThrows(BusinessException.class, () -> SkillManifest.validate(m));
        assertSingleLineHint(e, "outputs", "outputs: [");
    }

    @Test
    @DisplayName("校验：requires 写成单行文本 → 400（选填键出现就必须是列表）")
    void nonListRequiresIsRejected() {
        SkillManifest m = SkillManifest.parse(md(VALID + "requires: git\n"));

        BusinessException e = assertThrows(BusinessException.class, () -> SkillManifest.validate(m));
        assertSingleLineHint(e, "requires", "requires: [");
    }

    @Test
    @DisplayName("校验：inputs 写成单行文本 → 400")
    void nonListInputsIsRejected() {
        SkillManifest m = SkillManifest.parse(md(VALID + "inputs: 需求条目\n"));

        BusinessException e = assertThrows(BusinessException.class, () -> SkillManifest.validate(m));
        assertSingleLineHint(e, "inputs", "inputs: [");
    }

    // ------------------------------------------------------------
    // 校验：列表元素类型（outputs 例外）
    // ------------------------------------------------------------

    /**
     * {@code - 断言引擎: 是} 会被解析成键值对：能力名里混进说明文字，落库后前端渲染成
     * {@code 断言引擎=是}。用户看不出错，但能力匹配拿到的不是能力名——类型不齐必须在上传时拦。
     */
    @Test
    @DisplayName("校验：provides 的元素写成键值对 → 400，文案含 provides 与正确写法")
    void nonTextProvidesItemIsRejected() {
        SkillManifest m = SkillManifest.parse(md(
                "provides:\n  - 断言引擎: 是\n  - 用例生成\noutputs: [测试报告(markdown)]\n"));

        BusinessException e = assertThrows(BusinessException.class, () -> SkillManifest.validate(m));
        assertSingleLineHint(e, "provides", "provides: [");
        assertTrue(e.getMessage().contains("第 1 项"),
                "文案必须点出是第几项（否则用户要在整段清单里找），实际：" + e.getMessage());
        assertTrue(e.getMessage().contains("断言引擎"),
                "文案必须回显那一项的原文，实际：" + e.getMessage());
    }

    @Test
    @DisplayName("校验：requires 的元素写成键值对 → 400")
    void nonTextRequiresItemIsRejected() {
        SkillManifest m = SkillManifest.parse(md(VALID + "requires:\n  - git: 2.40\n"));

        BusinessException e = assertThrows(BusinessException.class, () -> SkillManifest.validate(m));
        assertSingleLineHint(e, "requires", "requires: [");
    }

    @Test
    @DisplayName("校验：inputs 的元素写成键值对 → 400")
    void nonTextInputsItemIsRejected() {
        SkillManifest m = SkillManifest.parse(md(VALID + "inputs:\n  - 需求条目: 可选\n"));

        BusinessException e = assertThrows(BusinessException.class, () -> SkillManifest.validate(m));
        assertSingleLineHint(e, "inputs", "inputs: [");
    }

    @Test
    @DisplayName("校验：outputs 用对象写法是合法的，不得被元素类型校验误杀")
    void objectOutputsItemsAreAllowed() {
        SkillManifest m = SkillManifest.parse(md(
                "provides: [断言引擎]\n"
                        + "outputs:\n  - name: test-report\n    type: markdown\n  - name: coverage\n    type: json\n"));

        SkillManifest.validate(m);
        List<?> outputs = assertInstanceOf(List.class, m.raw().get("outputs"));
        assertEquals(2, outputs.size());
        assertInstanceOf(Map.class, outputs.get(0), "outputs 的元素保持允许键值对");
    }

    // ------------------------------------------------------------
    // 校验：合法清单放行
    // ------------------------------------------------------------

    @Test
    @DisplayName("校验：provides + outputs + requires + inputs + apiRange 齐全 → 不抛")
    void validManifestPasses() {
        SkillManifest m = SkillManifest.parse(md(
                VALID
                        + "requires:\n  - git\n  - maven\n"
                        + "inputs:\n  - 需求条目\n  - 变更代码\n"
                        + "apiRange: \">=1.0 <2.0\"\n"));

        SkillManifest.validate(m);
        assertNotNull(m.raw().get("provides"));
        assertNotNull(m.raw().get("inputs"));
        assertEquals(">=1.0 <2.0", m.scalar("apiRange"));
    }

    @Test
    @DisplayName("校验：选填键全部省略也能过（provides + outputs 即可）")
    void minimalManifestPasses() {
        SkillManifest m = SkillManifest.parse(md(VALID));
        SkillManifest.validate(m);
    }
}
