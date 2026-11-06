package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 故事迭代迁移留痕（只追加、不可改删）。
 */
@Data
@Entity
@Table(name = "story_sprint_history")
public class StorySprintHistory {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long userStoryId;

    /** 可空 = 首次挂载。 */
    private Long fromSprintId;

    private Long toSprintId;

    private Long operatorId;
    private String operatorName;

    @Column(nullable = false)
    private Instant operateTime = Instant.now();

    @Column(length = 512)
    private String reason;
}
