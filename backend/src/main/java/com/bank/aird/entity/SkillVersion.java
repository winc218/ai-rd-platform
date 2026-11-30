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

    /**
     * 上传原件（完整 SKILL.md，<b>含</b> front-matter）的指纹，只作档案留痕。
     *
     * <p>不要拿它做执行期的完整性比对：执行读的是 {@link #promptTemplate}（已剥 front-matter），
     * 两者不是同一份字节，重算必然对不上。</p>
     */
    @Column(length = 64)
    private String contentSha256;

    /**
     * 可执行正文（{@link #promptTemplate}）的 SHA-256 基线，执行前比对用（V48）。
     *
     * <p>与 {@link #contentSha256} 的分工：那一列是「上传的原件长什么样」（备查），
     * 这一列是「要喂给模型的那段文字长什么样」（执行前校验是否被绕过界面改过）。
     * 为 null 表示该版本采集于 V48 之前、没有基线 —— 按"未记录"放行，不当作被篡改。</p>
     */
    @Column(length = 64)
    private String templateSha256;
}
