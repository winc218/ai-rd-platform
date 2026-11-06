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
}
