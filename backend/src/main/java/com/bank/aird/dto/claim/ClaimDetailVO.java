package com.bank.aird.dto.claim;

import com.bank.aird.entity.CodeClaimRecord;
import com.bank.aird.entity.CodeGenTask;

import java.time.Instant;

/**
 * 认领详情视图（对齐 07 §21.4 接口 55）。
 *
 * <p>汇总任务认领子态 + 认领记录 + 等待天数（{@code waitDays}，供前端「等待天数」展示）。</p>
 */
public record ClaimDetailVO(
        Long taskId,
        Long requirementId,
        Long repoId,
        String repoName,
        String mode,
        String claimStatus,
        String claimStatusLabel,
        boolean claimed,
        Long claimedBy,
        String claimedByName,
        Long leaderId,
        String leaderName,
        Instant approvedAt,
        Instant approveWaitingSince,
        long waitDays,
        String mrIid,
        String mrUrl,
        String approveStateRaw,
        Long approverUserId,
        String approverGitAccount,
        String exceptionReason,
        int remindRound,
        Instant lastRemindAt) {

    public static ClaimDetailVO of(CodeGenTask task, CodeClaimRecord record, String repoName,
                                   String claimedByName, String leaderName) {
        Instant waitingSince = task.getApproveWaitingSince();
        long waitDays = waitingSince == null ? 0L
                : java.time.Duration.between(waitingSince, Instant.now()).toDays();
        String claimStatus = task.getClaimStatus() == null ? null : task.getClaimStatus().name();
        String claimStatusLabel = task.getClaimStatus() == null ? null : task.getClaimStatus().getLabel();
        return new ClaimDetailVO(
                task.getId(), task.getRequirementId(), task.getRepoId(), repoName,
                task.getMode() == null ? null : task.getMode().name(),
                claimStatus, claimStatusLabel,
                Boolean.TRUE.equals(task.getClaimed()), task.getClaimedBy(), claimedByName,
                task.getLeaderId(), leaderName,
                task.getApprovedAt(), waitingSince, waitDays,
                task.getMrIid(), task.getMrUrl(),
                record == null ? null : record.getApproveStateRaw(),
                record == null ? task.getClaimedBy() : record.getApproverUserId(),
                record == null ? null : record.getApproverGitAccount(),
                record == null ? null : record.getExceptionReason(),
                record == null || record.getRemindRound() == null ? 0 : record.getRemindRound(),
                record == null ? null : record.getLastRemindAt());
    }
}
