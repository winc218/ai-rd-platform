package com.bank.aird.service.parse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>prompt 里两套契约并存时的优先级裁决。</b>
 *
 * <p>背景：{@code PromptAssembler.buildSystemPrompt(:203-224)} 会把 SKILL.md 整篇塞进 system prompt，
 * 其中「## 输出约束」写的是 snake_case 字段（{@code conclusion / p0_open_count / review_opinion}）；
 * 同一份 prompt 里又有 {@code AiOutputSchemas.of(stage)} 的 camelCase schema。两套字段名同时出现在
 * 一个 system prompt 里，模型跟哪套就是概率事件——8080 那次真实调用走的是 camelCase 老路径，
 * 修复过的 snake_case 分支根本没被用到。绑定侧现在两套都认（本分支已修），所以不再丢数据，
 * 但 prompt 自身还在说两套，这件事必须在 prompt 里裁决掉。</p>
 *
 * <p>改法限制：只在 {@code outputContract()} 里加一行优先级，<b>不改 schema 本身、不改 SKILL.md</b>。
 * 因此这个测试既不检查 schema 文本，也不检查 SKILL 文本——它只钉住三件事：
 * ①裁决句在场；②裁决方向是「以输出 JSON Schema 为准」（不是反过来，否则等于把 snake_case 抬成唯一标准，
 * 而绑定侧的主字段是平台 camelCase）；③原有的禁止项一条没丢（改 prompt 别把老规矩弄丢，
 * 那是上一批刚稳定下来的解析成功率）。</p>
 */
class AiPromptEnhancerOutputContractTest {

    private final AiPromptEnhancer enhancer = new AiPromptEnhancer();

    @Test
    @DisplayName("必须明确裁决：模板正文的字段说明与 JSON Schema 冲突时以 Schema 为准")
    void contractDeclaresSchemaPrecedence() {
        String text = enhancer.outputContract();

        boolean hasPrecedence = text.contains("以【输出 JSON Schema】为准") || text.contains("以【输出 JSON Schema】为唯一标准");
        assertTrue(hasPrecedence,
                "两套字段名同时出现在一个 prompt 里而没有裁决，模型跟哪套就是概率事件：" + text);
    }

    @Test
    @DisplayName("裁决必须点名冲突来源（模板正文 / SKILL 的字段说明），否则模型不知道哪份是「正文」")
    void contractNamesTheLosingSource() {
        String text = enhancer.outputContract();

        assertTrue(text.contains("模板正文") || text.contains("字段说明"),
                "只说「以 Schema 为准」而不说清和谁冲突，等于换个地方继续含糊：" + text);
    }

    @Test
    @DisplayName("裁决不能反着写：不允许出现「以模板正文为准」这种反向表述")
    void contractNeverReversesPrecedence() {
        String text = enhancer.outputContract();

        assertFalse(text.contains("以模板正文为准") || text.contains("以 SKILL 为准"),
                "反向裁决会把 snake_case 抬成唯一标准，而绑定侧主字段是平台 camelCase：" + text);
    }

    @Test
    @DisplayName("原有四条硬约束一条不能丢")
    void contractKeepsExistingRules() {
        String text = enhancer.outputContract();

        assertTrue(text.contains("只输出一个 JSON 对象"), "「只输出一个 JSON」这条丢了，解析会重新开始踩前后缀：" + text);
        assertTrue(text.contains("<<<JSON"), "起始分隔符丢了：" + text);
        assertTrue(text.contains("JSON>>>"), "结束分隔符丢了：" + text);
        assertTrue(text.contains("字段名、类型、必填项一致"), "「严格按 Schema 输出」这条丢了：" + text);
        assertTrue(text.contains("禁止注释") && text.contains("禁止尾逗号"),
                "禁止项丢了，L1/L2 的解析成功率会掉：" + text);
    }
}
