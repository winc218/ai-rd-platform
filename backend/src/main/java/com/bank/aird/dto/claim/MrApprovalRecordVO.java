package com.bank.aird.dto.claim;

import com.bank.aird.entity.MrApprovalRecord;

import java.time.Instant;

/**
 * approve 回查记录视图（对齐 07 §21.4 接口 58）。
 */
public record MrApprovalRecordVO(
        Long id,
        Long codeGenTaskId,
        Long claimRecordId,
        String mrIid,
        String approveStateRaw,
        String approversJson,
        Long matchedApproverUserId,
        boolean approvalMatched,
        String detectSource,
        Instant detectedAt) {

    public static MrApprovalRecordVO of(MrApprovalRecord r) {
        return new MrApprovalRecordVO(r.getId(), r.getCodeGenTaskId(), r.getClaimRecordId(),
                r.getMrIid(), r.getApproveStateRaw(), r.getApproversJson(),
                r.getMatchedApproverUserId(), Boolean.TRUE.equals(r.getApprovalMatched()),
                r.getDetectSource(), r.getDetectedAt());
    }
}
