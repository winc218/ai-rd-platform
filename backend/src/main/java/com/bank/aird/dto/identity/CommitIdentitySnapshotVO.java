package com.bank.aird.dto.identity;

import com.bank.aird.entity.CommitIdentitySnapshot;

/**
 * 提交身份快照视图（对齐 07 §15.2.3 / §21.3 接口 54）。
 */
public record CommitIdentitySnapshotVO(
        Long id,
        Long codeGenTaskId,
        Long requirementId,
        Long repoId,
        String mode,
        String authorName,
        String authorEmail,
        String committerName,
        String committerEmail,
        String emailDomain,
        String commitMessageMetaJson,
        String commitSha,
        Boolean injectedByPlatform,
        Long resolvedLeaderId,
        String leaderSource,
        String checkResult) {

    public static CommitIdentitySnapshotVO of(CommitIdentitySnapshot s) {
        return new CommitIdentitySnapshotVO(s.getId(), s.getCodeGenTaskId(), s.getRequirementId(),
                s.getRepoId(), s.getMode() == null ? null : s.getMode().name(),
                s.getAuthorName(), s.getAuthorEmail(), s.getCommitterName(), s.getCommitterEmail(),
                s.getEmailDomain(), s.getCommitMessageMetaJson(), s.getCommitSha(),
                s.getInjectedByPlatform(), s.getResolvedLeaderId(),
                s.getLeaderSource() == null ? null : s.getLeaderSource().name(),
                s.getCheckResult() == null ? null : s.getCheckResult().name());
    }
}
