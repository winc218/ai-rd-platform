package com.bank.aird.dto.codegen;

import java.util.List;

/**
 * 跨仓库统一提交响应（对齐 07 §9.6 接口 43 / §8.2）。
 *
 * @param requirementId 需求 id
 * @param xrepoGroupId  统一提交组 id（同一需求多仓库一致）
 * @param strategy      生效放行策略
 * @param tasks         逐仓库任务摘要
 * @param releaseGate   放行门槛检查结果
 */
public record CrossRepoSubmitResponse(
        Long requirementId,
        String xrepoGroupId,
        String strategy,
        List<RepoTaskItem> tasks,
        RepoReleaseGateVO releaseGate) {

    /**
     * 单仓库任务摘要。
     */
    public record RepoTaskItem(
            Long taskId,
            Long repoId,
            String repoKey,
            String repoName,
            String mode,
            String status,
            String statusLabel,
            String branchName,
            String mrIid,
            String mrUrl,
            String commitSha) {
    }
}
