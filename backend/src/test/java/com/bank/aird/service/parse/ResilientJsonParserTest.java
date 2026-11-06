package com.bank.aird.service.parse;

import com.bank.aird.config.AiParseConfig;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AI 多级容错解析链（T11，对齐 07 §26.3）：L1~L5 逐级降级、命中即止、质量标记。
 */
class ResilientJsonParserTest {

    /** 目标 Schema（模拟结构化输出：故事条目）。 */
    record Story(String id, String title, int point) {
    }

    private ResilientJsonParser parser() {
        return new ResilientJsonParser(new AiParseConfig(new StandardEnvironment()));
    }

    @Test
    void l1DirectJsonHits() {
        AiJsonParser.ParsedJson p = parser().parse(
                "{\"id\":\"S1\",\"title\":\"在线申请\",\"point\":3}", Story.class);
        assertEquals(ResilientJsonParser.LEVEL_DIRECT, p.level(), "整体即合法 JSON → L1");
        assertFalse(p.degraded());
        assertFalse(p.needsHumanConfirm());
    }

    @Test
    void l2MarkdownFenceHits() {
        String raw = "以下为结构化结果：\n```json\n{\"id\":\"S2\",\"title\":\"审核\",\"point\":5}\n```\n（完）";
        AiJsonParser.ParsedJson p = parser().parse(raw, Story.class);
        assertEquals(ResilientJsonParser.LEVEL_FENCED, p.level(), "带 markdown 围栏 → L2");
        assertFalse(p.degraded(), "L2 未降级");
        assertFalse(p.needsHumanConfirm());
        assertTrue(p.json().contains("\"S2\""));
    }

    @Test
    void l2AngleDelimiterFenceHits() {
        String raw = "<<<JSON\n{\"id\":\"S3\",\"title\":\"查询\",\"point\":2}\nJSON>>>";
        AiJsonParser.ParsedJson p = parser().parse(raw, Story.class);
        assertEquals(ResilientJsonParser.LEVEL_FENCED, p.level(), "固定分隔符包裹 → L2");
    }

    @Test
    void l3BracketedExtractionHits() {
        String raw = "模型回答：{\"id\":\"S4\",\"title\":\"统计\",\"point\":8} 以上就是结果，请查收。";
        AiJsonParser.ParsedJson p = parser().parse(raw, Story.class);
        assertEquals(ResilientJsonParser.LEVEL_BRACKETED, p.level(), "前后有说明文字 → L3");
        assertTrue(p.degraded(), "L3 降级");
        assertFalse(p.needsHumanConfirm(), "L3 未到人工确认阈值（默认 4）");
    }

    @Test
    void l4FieldRegexExtractionHits() {
        // 结构破损（无外层花括号，且字段间以换行分隔）→ 字段级正则抽取组装
        String raw = "\"id\": \"S5\"\n\"title\": \"草稿保存\"\n\"point\": 3\n";
        AiJsonParser.ParsedJson p = parser().parse(raw, Story.class);
        assertEquals(ResilientJsonParser.LEVEL_FIELD_REGEX, p.level(), "字段可辨 → L4");
        assertTrue(p.degraded());
        assertTrue(p.needsHumanConfirm(), "L4 需人工确认（§26.5）");
    }

    @Test
    void l5UnresolvedWhenNothingExtractable() {
        AiJsonParser.ParsedJson p = parser().parse("模型本次未返回任何结构化内容，仅自然语言作答。", Story.class);
        assertEquals(ResilientJsonParser.LEVEL_UNRESOLVED, p.level(), "无可辨字段 → L5");
        assertTrue(p.degraded());
        assertTrue(p.needsHumanConfirm(), "L5 需人工校验/补录");
        assertTrue(p.json().contains("自然语言"), "L5 保留 AI 原文（供人工修正）");
    }

    @Test
    void l4DisabledGoesStraightToL5() {
        AiParseConfig cfg = new AiParseConfig(new StandardEnvironment());
        cfg.setL4Enabled(false);
        ResilientJsonParser p = new ResilientJsonParser(cfg);
        AiJsonParser.ParsedJson result = p.parse("\"id\": \"S6\"\n\"title\": \"x\"\n\"point\": 1", Story.class);
        assertEquals(ResilientJsonParser.LEVEL_UNRESOLVED, result.level(), "L4 关闭 → 直接 L5");
    }

    @Test
    void qualityWeightPerLevel() {
        assertEquals(1.0, ResilientJsonParser.qualityWeight(1));
        assertEquals(0.9, ResilientJsonParser.qualityWeight(2));
        assertEquals(0.7, ResilientJsonParser.qualityWeight(3));
        assertEquals(0.5, ResilientJsonParser.qualityWeight(4));
        assertEquals(0.2, ResilientJsonParser.qualityWeight(5));
    }

    @Test
    void l5HumanConfirmEntryCanBeDisabled() {
        AiParseConfig cfg = new AiParseConfig(new StandardEnvironment());
        cfg.setL5HumanConfirmEnabled(false);
        ResilientJsonParser p = new ResilientJsonParser(cfg);
        AiJsonParser.ParsedJson result = p.parse("完全无法解析的内容", Story.class);
        assertEquals(ResilientJsonParser.LEVEL_UNRESOLVED, result.level());
        assertFalse(result.needsHumanConfirm(), "人工校验入口关闭 → 不标需人工确认（调用方 fail-closed）");
    }
}
