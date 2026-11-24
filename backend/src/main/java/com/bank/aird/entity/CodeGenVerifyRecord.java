package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 代码生成回查记录（审计，只追加不可改，对齐 07 §2.2.8 + §15.2.8 扩展）。
 */
@Data
@Entity
@Table(name = "code_gen_verify_record")
public class CodeGenVerifyRecord {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long codeGenTaskId;

    private Long repoId;

    /** 被核实分支。 */
    @Column(length = 128)
    private String branchName;

    @Column(nullable = false)
    private Boolean branchExists = false;

    /** 分支 HEAD。 */
    @Column(length = 64)
    private String headCommit;

    @Column(nullable = false)
    private Boolean commitExists = false;

    /** 与基线 diff 摘要（含变更文件数）。 */
    @Column(columnDefinition = "TEXT")
    private String diffSummary;

    @Column(nullable = false)
    private Boolean passed = false;

    /** 触发核实人。 */
    @Column(length = 128)
    private String operator;

    @Column(nullable = false)
    private Instant verifyTime = Instant.now();

    // ---------- v1.1 扩展（对齐 §15.2.8：模式B author 校验） ----------

    @Column(length = 128)
    private String authorName;

    @Column(length = 256)
    private String authorEmail;

    @Column(length = 128)
    private String committerName;

    @Column(length = 256)
    private String committerEmail;

    /** author 是否与登记牵头人一致（模式B）。 */
    private Boolean identityMatched;

    /** 不一致原因（"实际：X，应为：Y"）。 */
    @Column(length = 512)
    private String identityMismatchReason;

    /**
     * 本次回查得到的<b>变更文件数</b>（V39；可为空）。
     *
     * <p><b>为什么单独成列</b>：证据等级 E2 的判据是「commit 存在 ∧ 变更文件数 &gt; 0」，
     * 而原来这个数只活在 {@link #diffSummary} 那句中文里。解析中文算等级是禁止的（文案一改就静默漂移），
     * 用 {@link #passed} 算更不行——它的实际值是 {@code E2 ∧ A1}。</p>
     *
     * <p><b>空值的含义是「当时没有记录」</b>：本列上线前的历史行没有这个数（回填等于编造）。
     * 历史行只允许借 {@code passed=true} 单向推导 E2；{@code passed=false} 的历史行推不出任何东西。</p>
     */
    @Column(name = "changed_file_count")
    private Integer changedFileCount;

    /**
     * 对账差额的状态（V43 / P7）：{@code KNOWN} / {@code UNKNOWN} / {@code TRUNCATED} /
     * {@code NOT_APPLICABLE} 的枚举名。
     *
     * <p><b>null 的含义是「这一行产生于 P7 之前，没有采集过」</b>（历史行，不回填）。
     * 渲染侧必须写成"未采集"，<b>不得</b>当成"全部在核对范围内"——那是把"我不知道"
     * 说成"我查过没问题"。</p>
     *
     * <p><b>与本表的 {@link #passed} 无关</b>：差额永不参与放行判定。</p>
     */
    @Column(name = "unmatched_state", length = 24)
    private String unmatchedState;

    /**
     * 对账差额的路径清单（V43 / P7），"、"分隔，上限 2000 字符（超了截断并在末尾写"等 N 个"）。
     *
     * <p>与 {@link #unmatchedState} 配套：state 为 null（历史行）时本列也是 null；
     * state 为 {@code KNOWN} 且本列为空串，表示"查过了，确实没有差额外文件"。</p>
     */
    @Column(name = "unmatched_files", columnDefinition = "TEXT")
    private String unmatchedFiles;
}
