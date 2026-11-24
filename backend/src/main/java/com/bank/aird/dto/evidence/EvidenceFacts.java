package com.bank.aird.dto.evidence;

import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.AncestryState;
import com.bank.aird.enums.ChangedCountSource;
import com.bank.aird.enums.MergedStageEnum;

import java.time.Instant;
import java.util.List;

/**
 * 单个阶段的<b>事实篮子</b>（不可变）。判定器只读它，不碰数据库、不碰外部 API。
 *
 * <p><b>为什么要把事实和判定分开</b>：等级是派生量。若判定函数里顺手查一次库，就很难证明
 * 「查等级不写库、不调 Git 平台」——而这两条是硬红线（设计 §5.3：外部调用只允许发生在
 * 「回查」与「接收报告」两个时点）。把事实收集成一个 record 之后，"零 I/O"在编译期就成立了：
 * {@code EvidenceLevelResolver} 的方法签名里没有 Repository、没有 Client。</p>
 *
 * <p><b>字段名即导出件「判定依据」列的键名</b>（设计 §6.3），改名字会同时改导出件的列内容，
 * 所以这里的命名要当成契约对待。</p>
 *
 * @param stage                 阶段
 * @param requirementId         需求
 * @param repoId                目标仓库（可为空：需求尚未关联仓库）
 * @param provider              托管平台（GITLAB / GITHUB），决定 E4 可达性
 * @param branchName            分支名
 * @param codeCommit            被验 code commit
 * @param baseRef               基线分支名（V37）
 * @param baseSha               基线 sha（V37）
 * @param verifyRecordId        ⑤ 回查记录 id（无回查时为 null）
 * @param verifyTime            回查时间
 * @param branchExists          分支是否存在
 * @param commitExists          被验 commit 是否存在
 * @param headCommit            分支 HEAD
 * @param changedFileCount      变更文件数（<b>只能来自整数列</b>，不许解析 {@code diff_summary} 的中文）
 * @param changedCountSource    该数字的来源（COLUMN / IMPLIED_BY_PASSED / MISSING）
 * @param passed                回查总判定。注意其实际值是 {@code E2 ∧ A1}，<b>只允许</b>用于
 *                              {@code IMPLIED_BY_PASSED} 的单向推导，禁止单独判 E2
 * @param authorName            git author 名（自述）
 * @param authorEmail           git author 邮箱（自述）
 * @param identityMatched       作者↔牵头人三值判定（TRUE/FALSE/null）
 * @param identityMismatchReason 身份侧原因原文（{@code 实际：…，应为：…} 或「未解析/未配置」）
 * @param ingestId              报告接收记录 id（无报告时为 null）
 * @param ingestStage           报告所属阶段
 * @param ingestedAt            接收时间
 * @param declaredCommit        上传时声明的 commit
 * @param buildInfoCommit       {@code build-info.json} 里自述的 commit
 * @param ownership             归属三态（既有语义，本次不动）
 * @param ownershipBasis        归属凭据来源
 * @param receiptState          接收结论（既有语义，本次不动）
 * @param reportCommit          报告所在提交（E3 通道写入；上传通道为 null）
 * @param reportTreeVerified    代码树对账结论（E3 通道写入；未做为 null）
 * @param reportTreePaths       对账命中的文件路径（逗号分隔）
 * @param reportTreeNote        对账说明（失败原因等）
 * @param ancestryState         祖先关系（E4 唯一依据）
 * @param ancestryReason        祖先关系的说明
 * @param productPresent        该阶段是否存在「人写的或模型生成的」产物（E1 的唯一输入）
 * @param dependsOn             ⑧ 依赖的下游评估（⑥⑦），其余阶段为空
 */
public record EvidenceFacts(
        MergedStageEnum stage,
        Long requirementId,
        Long repoId,
        String provider,
        String branchName,
        String codeCommit,
        String baseRef,
        String baseSha,
        Long verifyRecordId,
        Instant verifyTime,
        Boolean branchExists,
        Boolean commitExists,
        String headCommit,
        Integer changedFileCount,
        ChangedCountSource changedCountSource,
        Boolean passed,
        String authorName,
        String authorEmail,
        Boolean identityMatched,
        String identityMismatchReason,
        Long ingestId,
        MergedStageEnum ingestStage,
        Instant ingestedAt,
        String declaredCommit,
        String buildInfoCommit,
        TestReportIngest.Ownership ownership,
        TestReportIngest.Basis ownershipBasis,
        TestReportIngest.ReceiptState receiptState,
        String reportCommit,
        Boolean reportTreeVerified,
        String reportTreePaths,
        String reportTreeNote,
        AncestryState ancestryState,
        String ancestryReason,
        Boolean productPresent,
        List<EvidenceAssessment> dependsOn,
        /**
         * 对账差额的状态（P7 / V43）：{@code KNOWN} / {@code UNKNOWN} / {@code TRUNCATED} /
         * {@code NOT_APPLICABLE}。
         *
         * <p><b>{@code null} = 没采集过</b>（P7 之前的历史行）。导出件必须把它写成"未采集"，
         * <b>不得</b>省略这个键，也不得写成"全部在核对范围内"——省略等于让读者以为"没有差额"。</p>
         *
         * <p>追加在末位：本 record 是位置构造，插中间会静默打乱所有调用点的实参顺序。</p>
         */
        String unmatchedState,
        /** 差额路径条数（{@code KNOWN}/{@code TRUNCATED} 时为真数；其余为 null）。 */
        Integer unmatchedCount) {

    /**
     * 空事实（该阶段没有任何记录时使用，合成 E0）。
     *
     * <p>单列一个工厂而不是让调用方传 30 个 null：E0 是最常见的分支，手写 null 表最容易错位。</p>
     *
     * @param stage         阶段
     * @param requirementId 需求
     * @return 事实篮子（全部事实为 null，{@code productPresent=false}）
     */
    public static EvidenceFacts empty(MergedStageEnum stage, Long requirementId) {
        return new EvidenceFacts(stage, requirementId, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                null, null, null, null,
                null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, Boolean.FALSE, List.of(), null, null);
    }

    /**
     * 变更文件数是否<b>已知</b>（无论来自列还是推导）。
     *
     * <p>E2 必须问这一位：{@code null} 不等于 0——「读不出来」和「确实没变更」是两件事
     * （本仓因为把两者混成一个数栽过一次）。</p>
     *
     * @return true = 可以用作 E2 判据
     */
    public boolean changedCountKnown() {
        return changedFileCount != null
                || changedCountSource == ChangedCountSource.IMPLIED_BY_PASSED;
    }

    /** 是否有报告接收记录。 */
    public boolean hasIngest() {
        return ingestId != null;
    }
}
