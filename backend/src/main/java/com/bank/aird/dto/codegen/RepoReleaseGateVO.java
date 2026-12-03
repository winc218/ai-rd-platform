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
     * @param ready       是否就绪（依据见 {@code basis}）
     * @param basis       就绪依据枚举名：{@code VERIFIED_COMMIT} / {@code MR_OPENED} /
     *                    {@code LOCAL_VERIFIED} / {@code COMMIT_DECLARED} / {@code NONE}
     * @param basisLabel  依据的完整说法（含提交短 sha 或 MR 号）——<b>前端直接展示，不要自己拼</b>。
     *                    判定口径在 {@code DeliveryBasisSelector}，前端再拼一份迟早与后端不一致
     * @param artifactCount 该需求在该仓库的产物<b>总份数</b>。&gt;1 表示有多人/多次产物并存，
     *                    就绪结论取自其中依据最强的一份——界面上要说出来，不能让人以为只有一份
     */
    public record RepoReadinessItem(
            Long repoId,
            String repoKey,
            String repoName,
            String mode,
            String taskStatus,
            String taskStatusLabel,
            boolean ready,
            String basis,
            String basisLabel,
            int artifactCount) {
    }
}
