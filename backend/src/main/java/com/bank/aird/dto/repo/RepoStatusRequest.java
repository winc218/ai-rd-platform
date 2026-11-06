package com.bank.aird.dto.repo;

import com.bank.aird.enums.RepoStatus;

/**
 * 仓库状态变更请求（启停/索引态）。
 */
public record RepoStatusRequest(RepoStatus status) {
}
