package com.bank.aird.entity;

import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 代码生成任务（双模式核心，对齐 07 §2.2.7 + §15.2.7 扩展）。
 *
 * <p>一任务一仓库；多仓库 = 多任务，{@code xrepoGroupId} 聚合。含 ⑥ 认领子态扩展字段。</p>
 */
@Data
@Entity
@Table(name = "code_gen_task")
public class CodeGenTask {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long requirementId;

    private Long planId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private CodeGenMode mode = CodeGenMode.PLATFORM;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private CodeGenStatus status = CodeGenStatus.PENDING;

    /** 目标仓库（一任务一仓库）。 */
    private Long repoId;

    /** 分支名（feature/REQ-{planCode}-{seq}；模式B 为用户登记/回填）。 */
    @Column(length = 128)
    private String branchName;

    /** 容器内工作区路径 {planCode}/{reqCode}（模式A）。 */
    @Column(length = 512)
    private String workspacePath;

    /** 分布式锁 key（需求级 reqCode）。 */
    @Column(length = 128)
    private String lockKey;

    /** 冲突预检结果（写入 MR 描述，JSON）。 */
    @Column(columnDefinition = "TEXT")
    private String conflictReportJson;

    /**
     * 被路径闸门打回的文件明细（JSON 数组，元素 {@code {rawPath, reason}}）。
     *
     * <p><b>为什么要单独存一列，而不是塞进 {@link #errorMessage}</b>：那一列是
     * {@code VARCHAR(2000)}，放的是「模型产出 N 个文件，其中 M 个无法安全提交」这样一句
     * 给用户一眼看懂的话。明细塞进去会把这句话本身截断，任务列表整行变成乱码。</p>
     *
     * <p>空值有含义：{@code null} 表示「这次失败没记录明细」（历史上没这一列的任务），
     * 与「记录了、但一条都没被拒」是两件事，回查接口据此区分。</p>
     */
    @Column(columnDefinition = "TEXT")
    private String artifactRejectionsJson;

    /** 闸门判定时模型一共产出了几个文件。与明细同批写，未记录时为 null。 */
    private Integer artifactTotalFiles;

    /**
     * 本次是否走了「显式强制通道」跳过了 ⑤ 的前置状态门禁。
     *
     * <p><b>为什么必须落在任务行上</b>：跳过 ④ 人工确认是有代价的——模型真跑一次就是钱，
     * 产物还会直接进仓库。事后必须能回答「这次是谁、从哪个状态跳过的」，而审计日志会被轮转，
     * 页面能查到的只有任务行。</p>
     *
     * <p>空值有含义：{@code null} = 未跳过（或历史任务无从得知），与 {@code false}
     * 「确认没跳过」不同——把「不知道」写成「没跳过」会让复盘时看不出边界。</p>
     */
    private Boolean stageGateBypassed;

    /** 强制跳过时进入前的状态（{@code RequirementStatus.name()}）；未跳过时为 null。 */
    @Column(length = 32)
    private String stageGateBypassFrom;

    /** 模式B：登记人。 */
    @Column(length = 128)
    private String registeredBy;

    /** 模式B：登记时间。 */
    private Instant registeredAt;

    /** 模式B：回查 GitLab 是否核实通过（放行依据）。 */
    @Column(nullable = false)
    private Boolean gitlabVerified = false;

    private Instant lastVerifyAt;

    /** 回查明细（分支/commit/diff 摘要，JSON）。 */
    @Column(columnDefinition = "TEXT")
    private String verifyDetailJson;

    /**
     * 最近一次回查的<b>结论</b>（一句话，给界面看；V36）。
     *
     * <p><b>为什么必须落库</b>：这个结论原来只活在那次 {@code POST .../verify} 的响应体里，
     * 关掉页面就没了。于是开发在任务行上只看到「回查失败阻断」，不知道是分支不存在、凭据无权、
     * 还是身份不一致（实际 vs 应为）——不知道该改什么，只能再点一次回查去"再问一遍"。</p>
     *
     * <p><b>写入纪律</b>：通过和失败都要写（通过时也有信息量，例如「变更文件数 6」）；
     * <b>中途抛异常时不写</b>，保持上一次的值——把「没查成」写成「查了不通过」会让人去改一个
     * 本来没问题的分支。写入端负责截断到 {@code 1000} 字符（VARCHAR(1000)）。</p>
     *
     * <p>{@code null} = 没有结论（从未回查，或历史任务），<b>不等于</b>「回查通过」。</p>
     */
    @Column(name = "verify_reason", length = 1000)
    private String verifyReason;

    /**
     * {@link #verifyReason} 那条结论的产出时间（V36）。
     *
     * <p>与既有的 {@link #lastVerifyAt} 是同一次回查的同一时刻：{@code lastVerifyAt} 是
     * 「回查动作发生过」的既有列（既有查询在用，不动它），这一列跟着 reason 一起写，
     * 让「原因」与「时间」永远同读同写，不出现"有原因没时间"的中间态。</p>
     */
    @Column(name = "verify_at")
    private Instant verifyAt;

    @Column(length = 64)
    private String mrIid;

    @Column(length = 512)
    private String mrUrl;

    @Column(length = 64)
    private String commitSha;

    /**
     * 回查的<b>基线分支名</b>（V37，如 {@code main}）：任务创建时仓库的默认分支。
     *
     * <p>只用于文案与排障；判定用 {@link #baseSha}。空 = 本任务未记录基线（历史任务，或创建时
     * 取基线失败）——那<b>不是</b>「没有基线差异」，回查会退化到「按该提交的变更文件数判定」，
     * 并在 reason 里写明。见 {@code GitLabSyncService#verifyBranchAndCommit}。</p>
     */
    @Column(name = "base_ref", length = 128)
    private String baseRef;

    /**
     * 基线分支在<b>任务创建时</b>的 HEAD（V37）。
     *
     * <p><b>为什么必须有它</b>：回查原来判「该 commit 的 diff 文件数 &gt; 0」，于是直接在默认分支上
     * 回查也会通过——那证明的是「这个 commit 改了文件」，不是「这条分支相对基线有交付」。
     * 有了 base_sha，回查才能问对问题：{@code compare(base_sha, head)} 有没有差异。</p>
     *
     * <p>为什么可空：取基线是一次网络调用，失败不该让任务创建失败（网络抖动 ≠ 业务阻断）。
     * 空值语义是「未记录基线」，回查走退化路径并如实说明。</p>
     */
    @Column(name = "base_sha", length = 64)
    private String baseSha;

    /** 跨仓库统一提交组 ID。 */
    @Column(length = 64)
    private String xrepoGroupId;

    /** 自闭环轮次（模式A）。 */
    @Column(nullable = false)
    private Integer retryRound = 0;

    // ---------- P0-2 按文件重做（V46） ----------

    /**
     * 该任务已被「按文件重做」成功合并的次数（V46）。
     *
     * <p><b>与 {@link #retryRound} 是两笔账</b>：{@code retryRound} 是"整任务生成重试了几轮"，
     * 由整任务重新生成驱动、重新生成时归零；本列是"人在这个任务的产物上单点补了几次"。
     * 共用一个数会让"改一个数同时动两件事"（PRD §3.6 明确要求分开）。
     * 因此本需求<b>不复用</b> {@code app.codegen.retry-default}，另立
     * {@code app.codegen.file-retry.max-rounds}。</p>
     *
     * <p><b>为什么 NOT NULL DEFAULT 0 不是编造</b>：历史任务确实从未被按文件重做过，
     * 次数必然是 0（详见 V46 注释第二节）。相比 NULL，NOT NULL 让"达上限 → 409"的比较点
     * 不必写 coalesce —— 漏一处就是"上限永不生效"，而那正是 PRD §3.6 要防的形态。</p>
     *
     * <p><b>只在合并成功时 +1</b>：额度是给"人决定再试一次"的预算，不是对"模型抽风"的罚款。
     * 按失败计数，用户会被自己无法控制的原因扣光额度。</p>
     */
    @Column(name = "file_retry_round", nullable = false)
    private Integer fileRetryRound = 0;

    /**
     * 上一次按文件重做时<b>被丢弃的越界路径清单</b>（{@code 、}分隔，V46）。
     *
     * <p>存的是"模型还想改、但用户没勾，因此没有落库"的路径。用户需要看到它，
     * 才能决定"那几个要不要也勾上重做一次"（PRD H2 的第三态）。</p>
     *
     * <p><b>绝不写进 {@link #errorMessage}</b>：那一列是"任务失败原因"，写进去会让一个
     * <b>成功</b>的任务在列表里显示成失败，用户会去重新生成 —— 白花的正是本需求要省的钱。
     * 写入端负责截断到 2000 字符（超了写「等 N 个」），见 V46 注释第三节。</p>
     *
     * <p>{@code null} = 没有记录（从未重做过，或历史任务），<b>不等于</b>「上次没有越界」。
     * 上一次越界为零时写入端应写空串而不是 NULL，让"记录了、一条都没有"与"没记录"可区分。</p>
     */
    @Column(name = "file_retry_extra_files", length = 2000)
    private String fileRetryExtraFiles;

    /**
     * 上一次按文件重做成功合并的时间（V46）。
     *
     * <p>{@code null} = 从未按文件重做过。历史行<b>不回填</b>：回填等于替它们编造
     * "上次重做发生在什么时候"。与 {@link #fileRetryRound} 的 0 同源——
     * 0 是必然为真的事实，NULL 是"没采集过"，两者不矛盾。</p>
     */
    @Column(name = "file_retry_at")
    private Instant fileRetryAt;

    // ---------- v1.1 扩展（对齐 §15.2.7：⑥ 认领子态） ----------

    /** 该仓库解析出的牵头人（=提交责任人=认领人）。 */
    private Long leaderId;

    @Enumerated(EnumType.STRING)
    @Column(length = 32)
    private ClaimStatus claimStatus;

    /** 是否已认领（PRD §8.1 验收字段）。 */
    @Column(nullable = false)
    private Boolean claimed = false;

    /** 认领人（=牵头人）。 */
    private Long claimedBy;

    // ---------- 产物归属（V52：代码产物按个人隔离） ----------

    /**
     * 这次生成是谁发起的。
     *
     * <p>与 {@link #leaderId}（仓库牵头人）、{@link #claimedBy}（MR 认领人）<b>都不是一回事</b>：
     * 前两个分别是"仓库属性"和"流程节点"的产物，而这个是操作事实，一定有值。
     * 它只有一个用途——决定<b>谁能看到、谁能拿走、谁能核对</b>这份产物。</p>
     *
     * <p>为什么不能复用 claimedBy：认领发生在 MR 之后，生成发生在之前。同一件事用
     * 不同阶段的字段表达，会让"谁该看到这份产物"随时间给出不同答案，那正是本字段要消灭的歧义。</p>
     */
    private Long ownerId;

    /** 发起人昵称。冗余存一份：列表要显示，且"当时是谁做的"比"现在叫什么"对审计更准。 */
    private String ownerName;

    /** approve 时间。 */
    private Instant approvedAt;

    /** 进入 WAIT_APPROVE 的起始时间（用于等待天数/催办计算）。 */
    private Instant approveWaitingSince;

    /** 关联 CommitIdentitySnapshot。 */
    private Long identitySnapshotId;

    // ---------- 失败可读性（§4.1：失败卡要带原始错误摘要 + 执行留痕 id） ----------

    /**
     * 本次失败的原因摘要（模型给的原文或上游错误，原样保留，不加工成「请重试」这类空话）。
     *
     * <p>为什么必须落库：任务失败后用户看到的第一句话就是这个字段。没有它，页面只能说
     * 「提交到仓库失败：原因未记录」——那句话对用户没有任何可操作性。</p>
     */
    @Column(length = 2000)
    private String errorMessage;

    /**
     * 触发本次失败的 AI 执行留痕 id（{@code skill_execution_log.id}）。
     *
     * <p>模型原文由 {@code AiRunRecorder.recordSuccess} 完整存进
     * {@code skill_execution_log.structured_output_json}（不截断）。有 id，用户就能回查原文、
     * <b>不必重跑一次模型</b>；没有 id，「模型输出已保存」这句话就是空的。</p>
     */
    private Long skillRunId;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
