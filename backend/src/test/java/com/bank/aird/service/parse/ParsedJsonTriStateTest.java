package com.bank.aird.service.parse;

import com.bank.aird.config.AiParseConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

import java.lang.reflect.Constructor;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AiJsonParser.ParsedJson} 的「需要人工确认」必须是三态（Boolean），不是二元（boolean）。
 *
 * <p><b>这里原来有过什么</b>：{@code boolean needsHumanConfirm}。它一进 record 就把答案压成
 * 两个值，而下游有三个不同的事实要区分：<b>要确认</b>（L3~L5）、<b>不用确认</b>（L1~L2）、
 * <b>没人问过</b>（解析链没跑，例如 ② 需规生成、⑪ 测试报告这类纯文本阶段）。
 * 前两个是判断，第三个是缺席；用 {@code boolean} 装第三个只能装成 {@code false}，
 * 于是「我不知道」被永久写成「我确认过，不需要」。
 *
 * <p>之所以改<em>类型</em>而不是改读取点：{@code ParsedJson} 全仓只有一个构造点
 * （{@link ResilientJsonParser}），却有十几个读取点。改类型时编译器会把每一个漏改的读取点
 * 变成编译错误；改读取点则只会把「今天这几个」改对，第十六个读取点明天照样能写成
 * {@code ? true : false} 而没人拦得住。
 *
 * <p>本类刻意<em>不</em>直接写 {@code new ParsedJson(..., null)}：那样在旧代码上是编译错误，
 * 编译失败不算合格的 RED。改用反射构造，旧代码上会真跑起来并失败。
 */
class ParsedJsonTriStateTest {

    /** 目标 Schema（模拟结构化输出：故事条目），与 ResilientJsonParserTest 同款。 */
    record Story(String id, String title, int point) {
    }

    /** 容器组件类型必须是 Boolean —— 这是编译期就拦得住漏改的那一层。 */
    @Test
    @DisplayName("ParsedJson.needsHumanConfirm 必须是 Boolean（不是 boolean）")
    void needsHumanConfirmComponentMustBeBoolean() {
        RecordComponent component = Arrays.stream(AiJsonParser.ParsedJson.class.getRecordComponents())
                .filter(c -> c.getName().equals("needsHumanConfirm"))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "ParsedJson 没有 needsHumanConfirm 这个组件 —— 是不是被改名或删掉了？"));

        assertEquals(Boolean.class, component.getType(),
                "needsHumanConfirm 仍是原始类型 boolean：解析链没跑过的阶段无法表达「没人问过」，"
                        + "只能写成 false，等于把「不知道」说成「已确认不需要」");
    }

    /** 第三个取值必须真能装进去，而不是只把类型改成包装类却永远不传 null。 */
    @Test
    @DisplayName("「没人问过」必须能表达为 null，而不是只能选 true/false")
    void unknownMustBeExpressibleAsNull() throws Exception {
        Constructor<?> canonical = Arrays.stream(AiJsonParser.ParsedJson.class.getDeclaredConstructors())
                .filter(c -> c.getParameterCount() == 4)
                .findFirst()
                .orElseThrow(() -> new AssertionError("ParsedJson 不是 4 个组件的 record —— 组件被增删过"));

        // 反射构造 null：旧代码（原始类型 boolean）会抛 IllegalArgumentException ——
        // 这就是「第三个取值根本装不进去」的直接证据。
        Object nobodyAsked = canonical.newInstance("{}", 1, false, null);
        assertNull(((AiJsonParser.ParsedJson) nobodyAsked).needsHumanConfirm(),
                "构造时传 null 却读出了别的值 —— 三态在这一层就已经漏掉了");
    }

    /**
     * 解析器自己跑过链，就必须给出结论 —— 不许把「我刚算出来的」也留成 null。
     *
     * <p>这一条防的是过度矫正：为了让类型编译通过，把 {@link ResilientJsonParser} 里
     * 算好的结果换成 {@code null} 交差。链跑过 = 有结论，没有例外。
     */
    @Test
    @DisplayName("解析链跑过的结果必须带结论，不许留 null 交差")
    void chainThatRanMustProduceAVerdict() {
        AiParseConfig cfg = new AiParseConfig(new StandardEnvironment());
        ResilientJsonParser parser = new ResilientJsonParser(cfg);

        AiJsonParser.ParsedJson direct = parser.parse(
                "{\"id\":\"S1\",\"title\":\"在线申请\",\"point\":3}", Story.class);
        assertEquals(ResilientJsonParser.LEVEL_DIRECT, direct.level(), "这条输入本该是 L1 直出");
        assertNotNull(direct.needsHumanConfirm(),
                "解析链跑到了 L" + direct.level() + " 却把「要不要人工确认」留成 null —— "
                        + "这与「没人问过」无法区分，等于把算出来的结论丢掉了");
        assertEquals(Boolean.FALSE, direct.needsHumanConfirm(), "L1 直出不该要求人工确认");

        AiJsonParser.ParsedJson unresolved = parser.parse("完全无法解析的内容", Story.class);
        assertEquals(ResilientJsonParser.LEVEL_UNRESOLVED, unresolved.level());
        assertTrue(Boolean.TRUE.equals(unresolved.needsHumanConfirm()),
                "L5 未解析出来是要人工确认的典型情形，却读成「不需要确认」");
    }
}
