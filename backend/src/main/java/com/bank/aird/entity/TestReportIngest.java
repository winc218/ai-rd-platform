package com.bank.aird.entity;

import com.bank.aird.enums.MergedStageEnum;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 一次测试报告接收的流水行（⑥⑦ 门禁的外部报告来源）。
 *
 * <h3>为什么不复用 {@code artifact_result}</h3>
 * <p>那张表的唯一键含 {@code user_story_id}（NOT NULL），而 jacoco/junit 报告是
 * <b>需求级/模块级</b>的，没有故事归属。塞一个 {@code userStoryId=0} 会在 ⑥⑦ 面板里
 * 长出一个叫「-」的假故事组——把「不知道属于谁」伪装成「属于某个故事」。</p>
 *
 * <h3>为什么每次接收都留一行（含失败）</h3>
 * <p>「这份报告对不上 commit」本身就是需要留痕的事实。只存最新一条成功记录，
 * 会让「曾经传过一份 commit 不符的报告」在事后完全查不到。聚合时按阶段取最新一行即可。</p>
 */
@Data
@Entity
@Table(name = "test_report_ingest")
public class TestReportIngest {

    /** 归属结论：只有 VERIFIED 的报告才允许参与门禁判定。 */
    public enum Ownership {
        /** {@code build-info.json} 的 commit 与目标 commit 一致。 */
        VERIFIED,
        /** 不一致：报告不是这个提交产出的。 */
        MISMATCH,
        /** 平台不知道该验哪个 commit（无平台记录且未声明），无法校验。 */
        UNVERIFIABLE
    }

    /**
     * {@code ownership=VERIFIED} 的<b>凭据来源</b>。
     *
     * <p>同一个 VERIFIED 有两种来路，可信度不同：</p>
     * <ul>
     *   <li>{@link #PLATFORM}：平台有该需求的提交记录，{@code build-info.json} 的 commit 与平台记录
     *       比对通过——有外部锚点。</li>
     *   <li>{@link #SELF_DECLARED}：平台没有该需求的提交记录（客户 CICD / 未跑 codegen），
     *       被验 commit 取自上传人声明，而 build-info 也出自上传人，比对两边同源、结果恒真。
     *       它只证明「报告自称对应某个提交」。</li>
     * </ul>
     * <p>不区分这两者，⑧ 报告的门禁表就只能显示「三项均达标」，看报告的人无法知道这些数字
     * 有没有外部锚点（{@code 26-证据分级与平台定位口径.md} §5.2）。</p>
     *
     * <p>MISMATCH / UNVERIFIABLE 不写 basis：报告不成立时，来源问题没有意义。</p>
     */
    public enum Basis {
        /** 与平台记录的提交比对通过。 */
        PLATFORM,
        /** 平台无记录，按上传人自己声明的 commit 记账（自证）。 */
        SELF_DECLARED
    }

    /**
     * 接收结论（<b>不是门禁结论</b>）。
     *
     * <p>覆盖率是否达标由 {@code CoverageGate} 判——两者分开存，避免「接收成功」
     * 被读成「门禁通过」。{@code 04} §A4 的三态在这里只表达「这份报告能不能用」。</p>
     */
    public enum ReceiptState {
        /** 报告成立、无用例失败（覆盖率是否达标另判）。 */
        PASS,
        /** 报告成立，但有用例失败/错误。 */
        FAIL,
        /** 归属不符、无法校验，或解析失败——既不判失败也不判通过。 */
        NOT_VERIFIED
    }

    @Id
    private Long id;

    @Column(nullable = false)
    private Long requirementId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private MergedStageEnum stage;

    /** 上传时声明的被验 commit；未声明为空。 */
    @Column(length = 64)
    private String commitSha;

    /** {@code build-info.json} 里声明的 commit——归属校验的唯一凭据。 */
    @Column(length = 64)
    private String buildInfoCommit;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Ownership ownership;

    /**
     * VERIFIED 的凭据来源；MISMATCH / UNVERIFIABLE 与存量行为空（= 来源未知，不猜）。
     *
     * <p>列由迁移 V33 增加，可空且无默认值：存量行无法回溯当时平台有没有提交记录。</p>
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "ownership_basis", length = 20)
    private Basis ownershipBasis;

    @Enumerated(EnumType.STRING)
    @Column(name = "receipt_state", nullable = false, length = 16)
    private ReceiptState receiptState;

    @Column
    private Double lineCoverage;

    @Column
    private Double branchCoverage;

    /** 接口覆盖率：本笔不产出（需要「用例 ↔ 接口清单」映射），恒为空。 */
    @Column
    private Double apiCoverage;

    @Column
    private Integer caseCount;

    @Column
    private Integer failureCount;

    @Column
    private Integer errorCount;

    @Column
    private Integer skippedCount;

    @Column
    private Double passRate;

    /** 失败用例名（最多 50 条，换行分隔）。 */
    @Column(length = 2048)
    private String failedCases;

    /** 给人看的一句话：为什么是现在这个结论。 */
    @Column(length = 512)
    private String note;

    @Column(length = 64)
    private String jacocoSha256;

    @Column(length = 64)
    private String junitSha256;

    @Column(length = 64)
    private String buildInfoSha256;

    /** 报告来源：目前只有 UPLOAD（人工上传）。 */
    @Column(nullable = false, length = 32)
    private String source = "UPLOAD";

    @Column(length = 64)
    private String ingestedBy;

    @Column(nullable = false)
    private Instant ingestedAt = Instant.now();

    // ---------- V40：报告与代码树的绑定（E3 的事实来源） ----------

    /**
     * 本次取树用的仓库。
     *
     * <p>留着它是为了让「这份报告的归属结论是怎么来的」可复核：同一个需求可能挂多个仓库，
     * 而报告只有一个 commit。</p>
     */
    @Column(name = "repo_id")
    private Long repoId;

    /**
     * 报告所在提交（= 取树用的那个 commit）。
     *
     * <p><b>只有对账通过才写</b>：没通过时「报告在哪个提交里」仍然未知。写一个值会让
     * 祖先探测（E4）拿着一份没被证明的提交去比先后——那是把「不知道」变成「比过」。</p>
     */
    @Column(name = "report_commit", length = 64)
    private String reportCommit;

    /**
     * 代码树对账结论（V40）。<b>三态，别把 null 读成 false</b>：
     * <ul>
     *   <li>{@code true}：对账通过（约定路径下同名文件内容与上传件 sha256 一致）；</li>
     *   <li>{@code false}：对账跑过且没通过，原因见 {@link #reportTreeNote} 的码前缀；</li>
     *   <li>{@code null}：<b>没做过对账</b>——本迁移之前的历史行，或归属本就不可信时不做。</li>
     * </ul>
     * <p>「历史上没做」和「查过不一致」是两种处境，导出件里必须能区分，所以这里不许用基本类型。</p>
     */
    @Column(name = "report_tree_verified")
    private Boolean reportTreeVerified;

    /** 对账命中的文件路径（逗号分隔）。 */
    @Column(name = "report_tree_paths", length = 512)
    private String reportTreePaths;

    /**
     * 对账说明，格式 {@code <STATE>：<中文说明>}。
     *
     * <p>STATE 是用来被机器读的码（{@code VERIFIED} / {@code PATH_NOT_CONVENTIONAL} /
     * {@code NOT_FOUND} / {@code MISMATCH} / {@code READ_FAILED}），所以它是列值的一部分而不是注释：
     * 「没找到」「内容不一致」「没读到」「没按约定路径提交」四者对用户的下一步动作完全不同，
     * 压成一句「未通过」等于什么都没说。</p>
     */
    @Column(name = "report_tree_note", length = 512)
    private String reportTreeNote;

    // ---------- V41：报告提交与代码提交的先后关系（E4 的唯一事实来源） ----------

    /**
     * 祖先关系（枚举名落库，见 V41 注释）。
     *
     * <p><b>NULL 与 UNKNOWN 是两件事</b>：{@code null} = 没做过探测（V41 之前的行，
     * 或 E3 没成立时压根不探测）；{@link AncestryState#UNKNOWN} = 探测过但没查到。
     * 前者不该被读成「平台查过」，后者不该被读成「查到了不是」。</p>
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "ancestry_state", length = 32)
    private com.bank.aird.enums.AncestryState ancestryState;

    /**
     * 祖先关系的说明（人话）。
     *
     * <p>{@link com.bank.aird.enums.AncestryState#UNKNOWN} 这一态的说明里<b>不得</b>出现
     * 「在先 / 在后」这类方向词：方向不知道就只说不知道，多写一个字都会被读成平台对先后表过态。</p>
     */
    @Column(name = "ancestry_note", length = 500)
    private String ancestryNote;
}
