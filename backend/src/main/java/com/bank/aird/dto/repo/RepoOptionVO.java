package com.bank.aird.dto.repo;

import com.bank.aird.entity.Repo;

/**
 * 仓库下拉选项视图（低权限、面向关联/设定等选择场景，对齐 07 §9.1 接口 1'）。
 *
 * <p>参照既有 {@code GET /users/options} 模式：<b>仅需登录</b>即可访问，供无 {@code repo:manage}
 * 权限的角色（如需求管理员）在下拉中选择仓库。</p>
 *
 * <p><b>最小暴露原则</b>：仅返回 {@code id / name / repoKey / type / status} 五个非敏感字段，
 * <b>绝不返回</b> {@code gitlabUrl / projectId / credentialRef / authMode / ownerId} 等敏感或运营字段。</p>
 */
public record RepoOptionVO(
        Long id,
        String name,
        String repoKey,
        String type,
        String status) {

    /** 由仓库实体组装选项（仅取最小字段集）。 */
    public static RepoOptionVO of(Repo r) {
        return new RepoOptionVO(
                r.getId(),
                r.getName(),
                r.getRepoKey(),
                r.getType() == null ? null : r.getType().name(),
                r.getStatus() == null ? null : r.getStatus().name());
    }
}
