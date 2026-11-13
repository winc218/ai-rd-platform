package com.bank.aird.ai.model;

import java.util.List;

/**
 * ③ 需规预评审意见（v1.2 新增：AI 出预评审意见，<b>人工保留最终拍板权</b>）。
 *
 * @param score          建议评分（0~100）
 * @param decision       建议结论
 * @param issues         发现的问题（P0/P1 合并列举，文案里自带级别）
 * @param suggestions    修改建议
 * @param summary        一段式预评审结论
 */
public record SpecReviewDraft(String score, String decision, List<String> issues,
                              List<String> suggestions, String summary) {
}
