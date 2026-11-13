package com.bank.aird.ai.model;

import com.bank.aird.enums.DecisionEnum;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * ① 需求可行性评审输出。
 *
 * <p><b>字段名与顺序与 {@code MockAiService.ReviewOutput} 完全一致，不得改动</b>：
 * JSON 字段名同时是解析链、留痕与前端渲染的对齐口径，改一个名字会让 Mock 基线的语义漂移。</p>
 */
public record ReviewOutput(BigDecimal score, DecisionEnum decision, int p0Open, int p1Open,
                           List<Map<String, Object>> dimensions, List<String> p0Issues,
                           List<String> p1Issues, String reviewOpinion,
                           List<String> modificationSuggestions, List<String> clarificationQuestions) {
}
