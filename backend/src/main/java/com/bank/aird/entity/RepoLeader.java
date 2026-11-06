package com.bank.aird.entity;

import com.bank.aird.enums.LeaderSource;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 仓库级牵头人（3 级取值来源，对齐 07 §15.2.2）。
 *
 * <p>取值优先级：STORY &gt; REPO（manualOverride 优先，默认取 Repo.ownerId）&gt; REQ；
 * 三者皆空 → 阻断。</p>
 */
@Data
@Entity
@Table(name = "repo_leader")
public class RepoLeader {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long repoId;

    /** 需求级牵头人（source=REQ）时填。 */
    private Long requirementId;

    /** 故事级牵头人（source=STORY）时填。 */
    private Long userStoryId;

    /** 牵头人（提交责任人 + 认领人）。 */
    @Column(nullable = false)
    private Long leaderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private LeaderSource source = LeaderSource.REPO;

    /** 是否人工指定（true 优先于自动解析）。 */
    @Column(nullable = false)
    private Boolean manualOverride = false;

    /** 命中的关联度得分（多故事命中同仓库时取最高者）。 */
    @Column(precision = 5, scale = 4)
    private BigDecimal matchScore;

    private Long createdBy;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
