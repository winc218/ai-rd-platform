package com.bank.aird.ai.model;

import java.util.List;

/**
 * ④ 特性与用户故事草稿（字段与 {@code MockAiService.FeatureDraft}/{@code StoryDraft} 一致）。
 */
public record FeatureDraft(String name, String description, List<StoryDraft> stories) {
}
