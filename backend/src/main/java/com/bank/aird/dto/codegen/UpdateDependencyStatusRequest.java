package com.bank.aird.dto.codegen;

import com.bank.aird.enums.DepStatus;

/**
 * 更新跨仓库变更依赖状态请求（对齐 07 §9.6 接口 42，目标态 {@code SYNCED}）。
 *
 * @param status 目标状态（{@code PENDING}/{@code SYNCED}/{@code IGNORED}）
 */
public record UpdateDependencyStatusRequest(DepStatus status) {
}
