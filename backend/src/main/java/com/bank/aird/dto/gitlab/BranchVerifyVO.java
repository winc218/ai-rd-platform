package com.bank.aird.dto.gitlab;

import com.bank.aird.service.GitLabSyncService;

/**
 * 分支回查结果视图（模式B 放行依据展示，对齐 07 §4.4 / §9.5 接口 36）。
 */
public record BranchVerifyVO(
        boolean branchExists,
        String headCommit,
        boolean commitExists,
        String diffSummary,
        boolean passed,
        String authorName,
        String authorEmail,
        String committerName,
        String committerEmail,
        Boolean identityMatched,
        String identityMismatchReason,
        String reason) {

    public static BranchVerifyVO of(GitLabSyncService.VerifyResult r) {
        return new BranchVerifyVO(r.branchExists(), r.headCommit(), r.commitExists(), r.diffSummary(),
                r.passed(), r.authorName(), r.authorEmail(), r.committerName(), r.committerEmail(),
                r.identityMatched(), r.identityMismatchReason(), r.reason());
    }
}
