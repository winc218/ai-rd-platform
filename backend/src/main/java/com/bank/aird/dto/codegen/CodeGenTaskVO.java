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
        /**
         * 本次任务对应的 AI 执行留痕 id（{@code skill_execution_log.id}），<b>成功与失败都可能有值</b>。
         *
         * <p>前端据此调 {@code GET /api/v1/ai/executions/{id}} 读本次实际生效的 {@code aiMode} /
         * {@code modelName} / token —— 任务表本身没有这两列，{@code skill_execution_log} 也没有反向的
         * 任务外键，所以这个 id 是唯一的通路。</p>
         *
         * <p><b>{@code null} 的含义是「本任务没有可用的留痕行」，不等于「不是 REAL」。</b>
         * Mock 模式同样留痕并返回 id；只有 Mock 留痕写入抛异常（记 WARN 后降级）或模型调用
         * 从未成功到写留痕时才是 null。拿 null 当「非真实模型」的证据会误判纯演示任务。</p>
         *
         * <p>语义在 v1.2 扩过一次：原先是「触发失败的留痕 id」（仅 gate 阻断时写），
         * 现在成功路径也写。按旧语义读（非 null 就以为失败）会读错。</p>
         */
        Long skillRunId,
        /**
         * 本次是否走了强制通道跳过 ⑤ 的前置状态门禁（即绕过 ④ 的人工确认）。
         *
         * <p>{@code null} = 未跳过（或历史任务无从得知）；{@code true} = 跳过了，
         * 跳之前的来源状态见 {@link #stageGateBypassFrom()}。</p>
         */
        Boolean stageGateBypassed,
        /** 强制跳过时进入前的需求状态（{@code RequirementStatus.name()}）；未跳过时为 null。 */
        String stageGateBypassFrom,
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
                t.getStageGateBypassed(), t.getStageGateBypassFrom(),
                t.getCreatedAt(), t.getUpdatedAt());
    }
}
