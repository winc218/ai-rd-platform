package com.bank.aird.dto.identity;

import java.util.List;

/**
 * 需求级提交身份预览（聚合各仓库，对齐 07 §16.2 R7 / §21.2 接口 52 / PRD §6.7C）。
 *
 * @param requirementId 需求
 * @param repos         逐仓库提交身份预览（author/committer/姓名/邮箱/域名 + 采用路径 + 阻断提示）
 */
public record CommitIdentityPreviewVO(
        Long requirementId,
        List<RepoIdentityPreviewVO> repos) {
}
