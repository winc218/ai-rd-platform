package com.bank.aird.entity;

import com.bank.aird.enums.BasisKind;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * AC 验收依据（一条 AC 可挂 0..N 条；<b>只追加、不可改、不可删</b>）。V45 / 设计 §2。
 *
 * <h3>为什么是独立子表而不是 AC 上的列</h3>
 * <p>「0..N + 不可删 + 只追加 + 可补挂」四件事，任何一件都无法用"AC 上的列"表达：
 * 列只能存最后一条，补挂会覆盖、撤销会丢历史。</p>
 *
 * <h3>两类依据的字段互斥（PRD §4.2）</h3>
 * <ul>
 *   <li>系统可核验（{@link BasisKind#REPORT_INGEST} / {@link BasisKind#COMMIT_VERIFY}）：
 *       {@link #factId} + {@link #factVerdictJson} 必填，{@link #statement} 必须为 null；</li>
 *   <li>人工声明（{@link BasisKind#MANUAL}）：{@link #statement} 必填，
 *       {@link #factId} / {@link #factVerdictJson} 必须为 null。</li>
 * </ul>
 * <p>这条约束<b>没有</b>写成数据库 CHECK（MySQL 8.0.16 以下静默忽略 CHECK，而本仓要同时跑 H2 与 MySQL），
 * 由写路径校验 + 全表扫描的断言测试守住。</p>
 *
 * <h3>唯一允许的 UPDATE</h3>
 * <p>把 {@link #voidedByUnaccept} 置 true（{@link #voidedAt} 同进同出）。{@code kind / factId /
 * factVerdictJson / statement / refText / seq / acceptRound} 一经写入<b>永不修改</b>——
 * 这是"依据不可编辑"的实现形态，动它就是缺陷。</p>
 */
@Data
@Entity
@Table(name = "acceptance_basis")
public class AcceptanceBasis {

    @Id
    private Long id;

    /** 所属 AC（{@code acceptance_criteria.id}）。 */
    @Column(nullable = false)
    private Long acId;

    /**
     * 该依据服务的那一轮验收。
     *
     * <p><b>轮次绑定的全部意义</b>：撤销时只作废本轮的行使，"撤销→重验收不会把上一轮的
     * 作废依据算回来"由此成为可在 SQL 里验证的事实，而不是一段注释。</p>
     */
    @Column(name = "accept_round", nullable = false)
    private Integer acceptRound;

    /** 该 AC 内的挂载序号（1..N，跨轮单调递增，<b>作废行的序号不重用</b>）。 */
    @Column(nullable = false)
    private Integer seq;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private BasisKind kind;

    /** 被指向的事实记录主键（REPORT_INGEST → test_report_ingest.id；COMMIT_VERIFY → code_gen_verify_record.id）。 */
    @Column(name = "fact_id")
    private Long factId;

    /**
     * 挂载那一刻从该事实读到的结论快照（JSON，只存关键投影）。
     *
     * <p>必须存，否则事后只剩最新值，"结论是否变化"这件事永远不可发现
     * （PRD §4.2 要求把"挂载时"与"现在"并置）。</p>
     */
    @Column(name = "fact_verdict_json", columnDefinition = "TEXT")
    private String factVerdictJson;

    /** 人工声明正文（MANUAL 必填，trim 后非空且非占位符）。 */
    @Column(columnDefinition = "TEXT")
    private String statement;

    /** 人工声明的可选引用标识（单号 / 会议纪要号 / commit 短号）。 */
    @Column(name = "ref_text", length = 256)
    private String refText;

    @Column(name = "recorded_by", nullable = false)
    private Long recordedBy;

    @Column(name = "recorded_at", nullable = false)
    private Instant recordedAt;

    /**
     * 撤销验收时置 true（依据不删、行数不减）。
     *
     * <p>新表可以有 DEFAULT FALSE：INSERT 那一刻"这条依据尚未失效"是事实而非猜测；
     * 代码永远显式写入，DEFAULT 只是护栏。</p>
     */
    @Column(name = "voided_by_unaccept", nullable = false)
    private Boolean voidedByUnaccept = false;

    /** 失效时间，与 {@link #voidedByUnaccept} 同进同出。 */
    @Column(name = "voided_at")
    private Instant voidedAt;
}
