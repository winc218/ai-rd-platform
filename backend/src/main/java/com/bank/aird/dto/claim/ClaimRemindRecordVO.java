package com.bank.aird.dto.claim;

import com.bank.aird.entity.ClaimRemindRecord;

import java.time.Instant;

/**
 * 催办记录视图（对齐 07 §21.4 接口 61）。
 */
public record ClaimRemindRecordVO(
        Long id,
        Long codeGenTaskId,
        int remindRound,
        String channel,
        Long targetUserId,
        boolean success,
        String dedupKey,
        Instant sentAt) {

    public static ClaimRemindRecordVO of(ClaimRemindRecord r) {
        return new ClaimRemindRecordVO(r.getId(), r.getCodeGenTaskId(),
                r.getRemindRound() == null ? 0 : r.getRemindRound(), r.getChannel(),
                r.getTargetUserId(), Boolean.TRUE.equals(r.getSuccess()), r.getDedupKey(),
                r.getSentAt());
    }
}
