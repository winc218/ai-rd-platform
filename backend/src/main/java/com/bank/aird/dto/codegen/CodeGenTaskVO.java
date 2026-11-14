package com.bank.aird.dto.codegen;

import com.bank.aird.entity.CodeGenTask;

import java.time.Instant;

/**
 * 代码生成任务视图（对齐 07 §9.5 接口 32/33）。
 */
public record CodeGenTaskVO(
        Long id,
        Long requirementId,
        Long planId,
        String mode,
        String modeLabel,
        String status,
        String statusLabel,
        Long repoId,
        String repoName,
        String branchName,
        String workspacePath,
        String lockKey,
        String conflictReportJson,
        String registeredBy,
        Instant registeredAt,
        boolean gitlabVerified,
        Instant lastVerifyAt,
        String verifyDetailJson,
        String mrIid,
        String mrUrl,
        String commitSha,
        String xrepoGroupId,
        int retryRound,
        Long leaderId,
        String claimStatus,
        boolean claimed,
        Long claimedBy,
        Instant approvedAt,
        Instant approveWaitingSince,
        Long identitySnapshotId,
        /** 本次失败的原因摘要（原样，不加工）。无失败时为空。 */
        String errorMessage,
        /** 触发失败的 AI 执行留痕 id，用户据此回查模型原文。 */
        Long skillRunId,
        Instant createdAt,
        Instant updatedAt) {

    public static CodeGenTaskVO of(CodeGenTask t, String repoName) {
        return new CodeGenTaskVO(
                t.getId(), t.getRequirementId(), t.getPlanId(),
                t.getMode() == null ? null : t.getMode().name(),
                t.getMode() == null ? null : t.getMode().getLabel(),
                t.getStatus() == null ? null : t.getStatus().name(),
                t.getStatus() == null ? null : t.getStatus().getLabel(),
                t.getRepoId(), repoName, t.getBranchName(), t.getWorkspacePath(), t.getLockKey(),
                t.getConflictReportJson(), t.getRegisteredBy(), t.getRegisteredAt(),
                Boolean.TRUE.equals(t.getGitlabVerified()), t.getLastVerifyAt(), t.getVerifyDetailJson(),
                t.getMrIid(), t.getMrUrl(), t.getCommitSha(), t.getXrepoGroupId(),
                t.getRetryRound() == null ? 0 : t.getRetryRound(),
                t.getLeaderId(),
                t.getClaimStatus() == null ? null : t.getClaimStatus().name(),
                Boolean.TRUE.equals(t.getClaimed()), t.getClaimedBy(), t.getApprovedAt(),
                t.getApproveWaitingSince(), t.getIdentitySnapshotId(),
                t.getErrorMessage(), t.getSkillRunId(),
                t.getCreatedAt(), t.getUpdatedAt());
    }
}
