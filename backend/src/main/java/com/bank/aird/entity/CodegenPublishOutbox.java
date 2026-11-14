package com.bank.aird.entity;

import com.bank.aird.enums.OutboxState;
import com.bank.aird.enums.OutboxStep;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 代码生成的发布 outbox：一次「把产物提交进仓库」的<b>可反复读取的事实</b>。
 *
 * <p><b>为什么要有这张表</b>：DB 行与远端 commit 不属于同一个事务，GitLab/GitHub 都不
 * 提供事务接口。没有这行事实时，进程在 HTTP 中途崩掉，程序只能猜——猜成功会让
 * 「代码没进仓库却显示已推送」，猜失败会对已经提交过的内容再提交一次。</p>
 *
 * <p>{@code expectedFileSet} 存的是<b>内容哈希</b>而不只是路径：远端只能告诉我们
 * 「某个 commit 改了哪些路径」，判断它是不是<b>我们那次</b>提交只能靠内容比对——
 * 同一路径可以是别人改的，也可以是上一次重试改的。</p>
 */
@Data
@Entity
@Table(name = "codegen_publish_outbox")
public class CodegenPublishOutbox {

    @Id
    private Long id;

    @Column(nullable = false)
    private Long codeGenTaskId;

    @Column(nullable = false)
    private Long requirementId;

    @Column(nullable = false)
    private Long repoId;

    @Column(nullable = false, length = 128)
    private String branchName;

    @Column(length = 128)
    private String baseRef;

    /**
     * 待提交内容的不可变快照，JSON：{@code [{path, contentSha256, action}]}。
     *
     * <p>快照意味着<b>写入后不再改</b>：重试也必须提交同一份内容，否则「恢复任务认领」
     * 这件事就没有可比对的基准。</p>
     */
    @Column(nullable = false, length = 65535)
    private String expectedFileSet;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private OutboxStep step = OutboxStep.BRANCH_READY;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private OutboxState state = OutboxState.PENDING;

    @Column(nullable = false)
    private Integer attempt = 0;

    private Instant lastAttemptAt;

    private Instant nextRetryAt;

    @Column(length = 4000)
    private String lastError;

    @Column(length = 64)
    private String commitSha;

    @Column(length = 64)
    private String mrIid;

    @Column(length = 512)
    private String mrUrl;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
