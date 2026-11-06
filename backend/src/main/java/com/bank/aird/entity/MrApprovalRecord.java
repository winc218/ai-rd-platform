package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * approve 回查记录（审计，只追加不可改，对齐 07 §15.2.5）。
 */
@Data
@Entity
@Table(name = "mr_approval_record")
public class MrApprovalRecord {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long codeGenTaskId;

    private Long claimRecordId;

    @Column(length = 64)
    private String mrIid;

    @Column(length = 32)
    private String approveStateRaw;

    /** GitLab 返回的 approvers 列表快照（JSON）。 */
    @Column(columnDefinition = "TEXT")
    private String approversJson;

    /** 映射到的平台用户（=牵头人则通过）。 */
    private Long matchedApproverUserId;

    /** approve 归属是否匹配（PRD §4M.4 / #57）。 */
    @Column(nullable = false)
    private Boolean approvalMatched = false;

    /** WEBHOOK（事件驱动）/ POLLING（定时轮询兜底）。 */
    @Column(length = 32)
    private String detectSource;

    /**
     * 去重键（= {@code sha256(taskId|mrIid|approvers)}），唯一约束。
     *
     * <p>防止 webhook 与轮询双通道<b>真并发</b>命中同一 MR 时重复追加记录（P2-2）。</p>
     */
    @Column(length = 64, unique = true)
    private String dedupKey;

    @Column(nullable = false)
    private Instant detectedAt = Instant.now();
}
