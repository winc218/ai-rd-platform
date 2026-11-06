package com.bank.aird.dto.repo;

/**
 * 人工覆盖 AI 建议请求（保留 AI 原建议快照，对齐 07 §9.4）。
 */
public record RepoLinkOverrideRequest(Long repoId, String modulePath) {
}
