package com.bank.aird.dto.codegen;

import com.bank.aird.enums.DependencyType;

/**
 * 新增跨仓库变更依赖请求（对齐 07 §9.6 接口 41）。
 *
 * @param fromRepoId  变更来源仓库
 * @param toRepoId    需同步的目标仓库
 * @param type        依赖类型（缺省 {@code API_CONTRACT}）
 * @param description 说明
 * @param contractRef 契约引用（接口路径/字段名）
 */
public record RepoDependencyCreateRequest(
        Long fromRepoId,
        Long toRepoId,
        DependencyType type,
        String description,
        String contractRef) {
}
