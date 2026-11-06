package com.bank.aird.dto.identity;

/**
 * 仓库级牵头人人工指定请求（对齐 07 §21.2 接口 50 / PRD §6.7B）。
 *
 * @param leaderId      牵头人 {@code User.id}（必填）
 * @param requirementId 需求级作用域（可空）
 * @param userStoryId   故事级作用域（可空）
 */
public record RepoLeaderAssignRequest(
        Long leaderId,
        Long requirementId,
        Long userStoryId) {
}
