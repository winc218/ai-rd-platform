package com.bank.aird.dto.claim;

import java.util.List;

/**
 * 需求下各仓库认领状态汇总（对齐 07 §21.4 接口 56）。
 *
 * @param requirementId  需求
 * @param claims         各仓库认领明细
 * @param totalCount     涉及仓库任务总数
 * @param claimedCount   已认领数
 * @param unclaimedCount 未认领数
 * @param requireAllRepos 是否全仓库门槛（#59=A）
 * @param gateSatisfied  是否满足放行门槛（可进入 8 阶段⑥）
 */
public record RequirementClaimsVO(
        Long requirementId,
        List<ClaimDetailVO> claims,
        int totalCount,
        int claimedCount,
        int unclaimedCount,
        boolean requireAllRepos,
        boolean gateSatisfied) {
}
