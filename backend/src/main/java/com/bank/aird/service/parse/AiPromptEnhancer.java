package com.bank.aird.service.parse;

import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Prompt 层强化（对齐 07 §26.2：强制输出模板 + 分隔符约定 + few-shot + Schema 内嵌 + 禁止项）。
 *
 * <p>目的：<b>降低后级降级概率</b>——让模型尽量一次输出可被 L1/L2 直接命中的合法 JSON。
 * 固定包裹分隔符 {@code <<<JSON ... JSON>>>} 便于 L2/L3 精准定位提取。</p>
 */
@Component
public class AiPromptEnhancer {

    /** 固定包裹起始标记（对齐 §26.2 分隔符约定）。 */
    public static final String OPEN_MARKER = "<<<JSON";
    /** 固定包裹结束标记。 */
    public static final String CLOSE_MARKER = "JSON>>>";

    /**
     * 强化 basePrompt：拼接输出契约 + Schema + few-shot。
     *
     * @param basePrompt      Skill 原始 Prompt（任务描述）
     * @param schemaJson      该阶段 JSON Schema（可空）
     * @param fewShotExamples “输入 → 期望 JSON”示例（可空/空列表）
     * @return 强化后的 Prompt
     */
    public String enhance(String basePrompt, String schemaJson, List<String> fewShotExamples) {
        StringBuilder sb = new StringBuilder();
        if (basePrompt != null && !basePrompt.isBlank()) {
            sb.append(basePrompt.trim()).append("\n\n");
        }
        sb.append(outputContract());
        if (schemaJson != null && !schemaJson.isBlank()) {
            sb.append("\n【JSON Schema】\n```json\n").append(schemaJson.trim()).append("\n```\n");
        }
        if (fewShotExamples != null && !fewShotExamples.isEmpty()) {
            sb.append("\n【示例】\n");
            int i = 1;
            for (String ex : fewShotExamples) {
                if (ex == null || ex.isBlank()) {
                    continue;
                }
                sb.append("示例").append(i++).append("：\n").append(ex.trim()).append("\n");
            }
        }
        return sb.toString();
    }

    /** 输出契约（强制输出模板 + 分隔符约定 + 禁止项，对齐 §26.2）。 */
    public String outputContract() {
        return """
                【输出要求】
                1. 只输出一个 JSON 对象，以 %s 开头、%s 结尾，中间为合法 JSON；不要任何解释文字或前后缀。
                2. 严格按上方 JSON Schema 输出：字段名、类型、必填项一致。
                3. 若模板正文中的字段说明与【输出 JSON Schema】不一致，一律以【输出 JSON Schema】为准。
                4. 禁止使用 Markdown 表格、禁止注释、禁止尾逗号、禁止中文标点冒号。
                """.formatted(OPEN_MARKER, CLOSE_MARKER);
    }

    /** 用固定分隔符包裹一段 JSON（供 Mock/示例构造）。 */
    public String wrap(String json) {
        return OPEN_MARKER + "\n" + (json == null ? "" : json.trim()) + "\n" + CLOSE_MARKER;
    }
}
