package com.bank.aird.entity;

import com.bank.aird.enums.ClaimStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 认领记录（approve 卡点核心，每仓库任务一条，对齐 07 §15.2.4）。UNIQUE(codeGenTaskId)。
 */
@Data
@Entity
@Table(name = "code_claim_record")
public class CodeClaimRecord {
    @Id
    private Long id;

    @Column(nullable = false, unique = true)
    private Long codeGenTaskId;

    private Long requirementId;
    private Long repoId;

    @Column(length = 64)
    private String mrIid;

    @Column(length = 512)
    private String mrUrl;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ClaimStatus claimStatus = ClaimStatus.WAIT_APPROVE;

    /** GitLab 原始 approve 状态（approved/unapproved/not_supported）。 */
    @Column(length = 32)
    private String approveStateRaw;

    /** approve 人（映射到平台用户）。 */
    private Long approverUserId;

    /** GitLab approve 账号（归属核对）。 */
    @Column(length = 128)
    private String approverGitAccount;

    /** approve 时间。 */
    private Instant approvedAt;

    /** 认领人（=牵头人）。 */
    private Long claimedBy;

    /** 认领时间（=平台感知 approve 时间）。 */
    private Instant claimedAt;

    /** 异常原因（approve 人非牵头人 / 无法识别 / 长期未处理）。 */
    @Column(length = 512)
    private String exceptionReason;

    /** 已催办轮次。 */
    @Column(nullable = false)
    private Integer remindRound = 0;

    /** 最近催办时间。 */
    private Instant lastRemindAt;
}
