package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

/**
 * Skill 版本（SKILL.md 解析结果：front-matter + Prompt 模板 + Schema 快照）。
 */
@Data
@Entity
@Table(name = "skill_version")
public class SkillVersion {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long skillId;

    @Column(nullable = false, length = 32)
    private String version;

    /** DRAFT / ENABLED / DISABLED / ROLLED_BACK。 */
    @Column(nullable = false, length = 16)
    private String status = "ENABLED";

    @Column(length = 512)
    private String obsObjectKey;

    @Column(columnDefinition = "TEXT")
    private String frontMatterJson;

    @Column(columnDefinition = "LONGTEXT")
    private String promptTemplate;

    @Column(columnDefinition = "TEXT")
    private String inputSchemaJson;

    @Column(columnDefinition = "TEXT")
    private String outputSchemaJson;

    @Column(columnDefinition = "TEXT")
    private String modelParamsJson;

    @Column(nullable = false)
    private Boolean requiresExecution = false;

    @Column(nullable = false)
    private Boolean humanGate = false;

    @Column(length = 64)
    private String contentSha256;
}
