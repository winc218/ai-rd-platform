package com.bank.aird.entity;

import com.bank.aird.enums.DecisionEnum;
import jakarta.persistence.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * AI 可行性评审记录（评分/P0P1/三档结论/意见/修改建议/澄清问题 + 人工评审富文本）。
 */
@Data
@Entity
@Table(name = "review_record")
public class ReviewRecord {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long requirementId;

    private Long skillRunId;

    private BigDecimal score;

    @Column(columnDefinition = "TEXT")
    private String dimensionsJson;

    @Column(name = "p0_issues_json", columnDefinition = "TEXT")
    private String p0IssuesJson;

    @Column(name = "p1_issues_json", columnDefinition = "TEXT")
    private String p1IssuesJson;

    @Column(name = "p0_open_count", nullable = false)
    private Integer p0OpenCount = 0;

    @Column(name = "p1_open_count", nullable = false)
    private Integer p1OpenCount = 0;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private DecisionEnum decision;

    @Column(columnDefinition = "TEXT")
    private String reviewOpinion;

    @Column(columnDefinition = "TEXT")
    private String modificationSuggestionsJson;

    @Column(columnDefinition = "TEXT")
    private String clarificationQuestionsJson;

    /** 人工在线评审内容（HTML，服务端 XSS 白名单清洗后存储）。 */
    @Column(columnDefinition = "LONGTEXT")
    private String richContent;

    private Long reviewerId;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();

    /** v1.2：本条产物来自 Mock 还是真实模型（历史行默认 MOCK，是真话）。 */
    @Column(name = "ai_mode", length = 8)
    private String aiMode = "MOCK";
}
