package com.bank.aird.dto.identity;

import java.util.List;

/**
 * 需求级提交身份预览（聚合各仓库，对齐 07 §16.2 R7 / §21.2 接口 52 / PRD §6.7C）。
 *
 * @param requirementId 需求
 * @param repos         逐仓库提交身份预览（author/committer/姓名/邮箱/域名 + 采用路径 + 阻断提示）
 * @param gitlabMock    GitLab 是否 Mock 模式（取 {@code GitLabConfig.isMock()}；v1.1 B2 交付设定
 *                      预警分级的唯一事实来源——前端不得硬编码，缺失时显示「模式未知」中性态）
 */
public record CommitIdentityPreviewVO(
        Long requirementId,
        List<RepoIdentityPreviewVO> repos,
        boolean gitlabMock) {
}
