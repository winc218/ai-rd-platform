package com.bank.aird.ai.model;

import java.util.List;

/**
 * ④ 单个用户故事草稿（AC 列表 + 故事点 + 任务模板 + 优先级）。
 */
public record StoryDraft(String title, String description, List<String> acs,
                         int storyPoint, int taskTemplateId, int priority) {
}
