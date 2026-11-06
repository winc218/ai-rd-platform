package com.bank.aird.dto.claim;

/**
 * 认领一致性巡检请求（对齐 07 §21 接口 70、§18.8.2）。
 *
 * @param requirementId 按需求巡检（可空）
 * @param repoId        按仓库巡检（可空）
 */
public record ConsistencyCheckRequest(Long requirementId, Long repoId) {
}
