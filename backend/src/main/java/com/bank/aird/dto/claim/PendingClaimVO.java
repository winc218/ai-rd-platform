package com.bank.aird.dto.claim;

import com.bank.aird.entity.CodeGenTask;

import java.time.Instant;

/**
 * 未认领超时任务视图（对齐 07 §21.4 接口 62，运营排查）。
 */
public record PendingClaimVO(
        Long taskId,
        Long requirementId,
        Long repoId,
        String repoName,
        String mrIid,
        String mrUrl,
        String claimStatus,
        String claimStatusLabel,
        Long leaderId,
        Instant approveWaitingSince,
        long waitDays) {

    public static PendingClaimVO of(CodeGenTask t, String repoName, long waitDays) {
        return new PendingClaimVO(t.getId(), t.getRequirementId(), t.getRepoId(), repoName,
                t.getMrIid(), t.getMrUrl(),
                t.getClaimStatus() == null ? null : t.getClaimStatus().name(),
                t.getClaimStatus() == null ? null : t.getClaimStatus().getLabel(),
                t.getLeaderId(), t.getApproveWaitingSince(), waitDays);
    }
}
