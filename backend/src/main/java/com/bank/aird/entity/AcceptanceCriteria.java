package com.bank.aird.entity;

import com.bank.aird.enums.AcStatus;
import com.bank.aird.enums.AcceptGateState;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 验收条件（AC，独立结构化条目）。澄清两态 + 独立验收确认字段（互不覆盖）。
 */
@Data
@Entity
@Table(name = "acceptance_criteria")
public class AcceptanceCriteria {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long userStoryId;

    /** AC 编号 AC-{storyCode}-{seq}。 */
    @Column(nullable = false, length = 64)
    private String code;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AcStatus status = AcStatus.NOT_CLARIFIED;

    /** 计划会澄清确认。 */
    private Long clarifiedBy;
    private Instant clarifiedAt;

    /** 演示会验收确认（独立记录，不改变澄清状态）。 */
    private Long acceptedBy;
    private Instant acceptedAt;

    // ---------- V45：验收核验（轮次 / 开关标记 / 免证声明；全部 nullable，历史行不回填） ----------

    /**
     * 最近一次验收的轮次（<b>null = 从未被验收过</b>）。
     *
     * <p>{@code accept} 时 = 原值 + 1（首次 = 1）；{@code unaccept} 时<b>不清零</b>——
     * "曾经验收到第几轮"是排障与界面都要的事实。配套不变量：
     * {@code acceptedAt != null ⟹ acceptRound >= 1}。</p>
     */
    @Column(name = "accept_round")
    private Integer acceptRound;

    /**
     * 这次验收动作发生时核验开关是开还是关（{@link AcceptGateState}）。
     *
     * <p><b>null 的语义是"本版之前的验收"</b>（机制尚未存在，无可查标记），
     * <b>绝不是</b>"门禁关闭"——关闭是 {@link AcceptGateState#GATE_OFF}。
     * PRD A5：历史豁免靠显式标记，不得靠时间戳、不得读当前配置。</p>
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "gate_at_accept", length = 16)
    private AcceptGateState gateAtAccept;

    // ---------- 免证声明（D 态；三列同进同出） ----------
    // 为什么不建成 acceptance_basis 里 kind=EXEMPT 的一行：PRD 明确 D 态"依据条数 = 0"，
    // 免证进依据表会让"数依据"必须带 WHERE kind<>'EXEMPT'，漏写一处就把免证算成依据。

    /** 免证理由（trim 后非空、非占位符；≤512）。 */
    @Column(name = "exempt_reason", length = 512)
    private String exemptReason;

    /** 声明免证的人。 */
    @Column(name = "exempt_by")
    private Long exemptBy;

    /** 声明免证的时间。 */
    @Column(name = "exempt_at")
    private Instant exemptAt;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
