package com.bank.aird.dto.codegen;

import com.bank.aird.entity.CodeGenVerifyRecord;

import java.time.Instant;

/**
 * 回查记录视图（对齐 07 §9.5 接口 37）。
 */
public record VerifyRecordVO(
        Long id,
        Long codeGenTaskId,
        Long repoId,
        String branchName,
        boolean branchExists,
        String headCommit,
        boolean commitExists,
        String diffSummary,
        boolean passed,
        String operator,
        Instant verifyTime,
        String authorName,
        String authorEmail,
        String committerName,
        String committerEmail,
        Boolean identityMatched,
        String identityMismatchReason) {

    public static VerifyRecordVO of(CodeGenVerifyRecord r) {
        return new VerifyRecordVO(
                r.getId(), r.getCodeGenTaskId(), r.getRepoId(), r.getBranchName(),
                Boolean.TRUE.equals(r.getBranchExists()), r.getHeadCommit(),
                Boolean.TRUE.equals(r.getCommitExists()), r.getDiffSummary(),
                Boolean.TRUE.equals(r.getPassed()), r.getOperator(), r.getVerifyTime(),
                r.getAuthorName(), r.getAuthorEmail(), r.getCommitterName(), r.getCommitterEmail(),
                r.getIdentityMatched(), r.getIdentityMismatchReason());
    }
}
