package com.bank.aird.dto.claim;

import java.util.List;

/**
 * 认领一致性巡检结果（对齐 07 §21 接口 70、§18.8.2）。
 *
 * @param checkedCount    巡检任务数
 * @param inconsistentCount 不一致数
 * @param bypassDetected  是否存在「未认领却已合并」的绕过（§18.8.2）
 * @param findings        不一致明细
 */
public record ConsistencyCheckResultVO(
        int checkedCount,
        int inconsistentCount,
        boolean bypassDetected,
        List<Finding> findings) {

    /**
     * 单条不一致明细。
     *
     * @param taskId           任务
     * @param requirementId    需求
     * @param repoId           仓库
     * @param mrIid            MR IID
     * @param mrUrl            MR 链接
     * @param platformClaimStatus 平台认领状态
     * @param gitlabApproved  GitLab MR 实际 approve 状态（可空）
     * @param issue           不一致描述
     * @param bypass          是否属于「绕过平台」检测命中
     */
    public record Finding(
            Long taskId,
            Long requirementId,
            Long repoId,
            String mrIid,
            String mrUrl,
            String platformClaimStatus,
            Boolean gitlabApproved,
            String issue,
            boolean bypass) {
    }
}
