package com.bank.aird.ai.model;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.util.List;

/**
 * ③ 需规预评审意见（v1.2 新增：AI 出预评审意见，<b>人工保留最终拍板权</b>）。
 *
 * <p><b>兼容性由 {@link SpecReviewDraftDeserializer} 承担</b>，不动本记录的组件名与类型：
 * SKILL 的 {@code issues} 是对象数组，本记录保持 {@code List<String>}，由适配器渲染成
 * 一行可读文字（见该类注释里的「已知限制」）。</p>
 *
 * @param score          建议评分（0~100）
 * @param decision       建议结论
 * @param issues         发现的问题（P0/P1 合并列举，文案里自带级别）
 * @param suggestions    修改建议
 * @param summary        一段式预评审结论
 */

@JsonDeserialize(using = SpecReviewDraftDeserializer.class)
public record SpecReviewDraft(String score, String decision, List<String> issues,
                              List<String> suggestions, String summary) {
}
