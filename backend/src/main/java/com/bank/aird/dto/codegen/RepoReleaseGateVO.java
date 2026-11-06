package com.bank.aird.dto.codegen;

import java.util.List;

/**
 * 多仓库放行门槛检查结果（对齐 07 §8.1 / §18.6，PRD §4K.2 / §4N.1 / §4N.2）。
 *
 * @param pass          是否放行
 * @param strategy      生效策略（{@code STRICT} / {@code INDEPENDENT}）
 * @param notReadyRepos 未就绪仓库（{@code repoKey}）清单
 * @param details       逐仓库就绪明细
 * @param message       结论说明
 */
public record RepoReleaseGateVO(
        boolean pass,
        String strategy,
        List<String> notReadyRepos,
        List<RepoReadinessItem> details,
        String message) {

    /**
     * 单仓库就绪明细。
     *
     * @param repoId      仓库 id
     * @param repoKey     仓库业务键
     * @param repoName    仓库名
     * @param mode        任务模式
     * @param taskStatus  任务状态
     * @param taskStatusLabel 任务状态标签
     * @param ready       是否就绪（模式A：{@code MR_CREATED}/{@code REVIEWING}；模式B：{@code VERIFIED}）
     */
    public record RepoReadinessItem(
            Long repoId,
            String repoKey,
            String repoName,
            String mode,
            String taskStatus,
            String taskStatusLabel,
            boolean ready) {
    }
}
