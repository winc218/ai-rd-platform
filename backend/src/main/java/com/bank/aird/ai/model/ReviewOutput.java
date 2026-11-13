package com.bank.aird.ai.model;

import com.bank.aird.enums.DecisionEnum;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * ① 需求可行性评审输出。
 *
 * <p><b>字段名与顺序与 {@code MockAiService.ReviewOutput} 完全一致，不得改动</b>：
 * JSON 字段名同时是解析链、留痕与前端渲染的对齐口径，改一个名字会让 Mock 基线的语义漂移。
 * 因此对接 SKILL 的兼容工作在 {@link ReviewOutputDeserializer} 里做，不动本记录的组件名。</p>
 *
 * <p><b>为什么整个类挂反序列化器而不是逐字段 {@code @JsonAlias}</b>：SKILL 的
 * {@code issues} 是一个带 {@code severity} 的统一数组，平台要的是拆开的
 * {@code p0Issues}/{@code p1Issues}；再加「分数与结论取更严格一方」「有未闭环 P0 时封顶
 * CONDITIONAL」两条判定，都是跨字段逻辑，注解表达不了。</p>
 */
@JsonDeserialize(using = ReviewOutputDeserializer.class)
public record ReviewOutput(BigDecimal score, DecisionEnum decision, int p0Open, int p1Open,
                           List<Map<String, Object>> dimensions, List<String> p0Issues,
                           List<String> p1Issues, String reviewOpinion,
                           List<String> modificationSuggestions, List<String> clarificationQuestions) {
}
