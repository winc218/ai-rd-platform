package com.bank.aird.entity;

import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.IdentityCheckResult;
import com.bank.aird.enums.LeaderSource;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

/**
 * 提交身份快照（审计 + 模式B 校验，对齐 07 §15.2.3）。
 */
@Data
@Entity
@Table(name = "commit_identity_snapshot")
public class CommitIdentitySnapshot {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long codeGenTaskId;

    private Long requirementId;
    private Long repoId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private CodeGenMode mode = CodeGenMode.PLATFORM;

    @Column(length = 128)
    private String authorName;

    @Column(length = 256)
    private String authorEmail;

    @Column(length = 128)
    private String committerName;

    @Column(length = 256)
    private String committerEmail;

    /** 邮箱域名（提交身份预览展示）。 */
    @Column(length = 128)
    private String emailDomain;

    /** 将写入 commit message 的 Trailer 段快照（JSON）。 */
    @Column(columnDefinition = "TEXT")
    private String commitMessageMetaJson;

    @Column(length = 64)
    private String commitSha;

    /** 是否由平台注入身份（模式A=true；模式B=false）。 */
    @Column(nullable = false)
    private Boolean injectedByPlatform = true;

    /** 解析出的牵头人。 */
    private Long resolvedLeaderId;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private LeaderSource leaderSource;

    @Enumerated(EnumType.STRING)
    @Column(length = 32)
    private IdentityCheckResult checkResult;
}
