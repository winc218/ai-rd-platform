package com.bank.aird.dto.repo;

/**
 * 人工指定 需求/故事 ↔ 仓库 关联请求（source=MANUAL）。
 */
public record RepoLinkRequest(Long repoId, String modulePath, String reason) {
}
