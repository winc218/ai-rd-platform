package com.bank.aird.entity;

import com.bank.aird.enums.SourceEnum;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 用户故事（as a... I want... so that；挂迭代层；leader 为故事牵头人）。
 *
 * <p><b>版本化（④ 重生成）</b>：旧版置 {@code active=false} + {@code supersededAt}，
 * 新版 {@code version+1} 新增，<b>禁止物理删除</b>；{@code carryKey} 用于跨版本继承
 * 人工成果（AC 澄清、MANUAL_ADJUSTED 故事点、牵头人、故事-仓库关联）。</p>
 *
 * <p>⚠ {@code version} 是<b>业务版本号</b>，严禁标注 {@code @jakarta.persistence.Version}。</p>
 */
@Data
@Entity
@Table(name = "user_story")
public class UserStory {
    @Id
    private Long id;

    /** 故事编号 US-{requirementCode}-{seq}。 */
    @Column(nullable = false, unique = true, length = 192)
    private String code;

    @Column(nullable = false)
    private Long requirementId;

    /** 弱关联特性（可空）。 */
    private Long featureId;

    /** 迭代挂载点（同一时间仅属一个迭代）。 */
    private Long sprintId;

    private Integer storyPoint;

    /** AI_ESTIMATED / MANUAL_ADJUSTED。 */
    @Column(length = 16)
    private String storyPointSource;

    /** 任务模板 ID：0/2997240/3008364/3008363。 */
    private Integer taskTemplateId;

    /** 代码生成产出关联标识（分支/commit sha 等）。 */
    private String generatedCode;

    @Column(nullable = false, length = 256)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String description;

    /** UI 概览摘要；结构化真源为 acceptance_criteria 表。 */
    @Column(columnDefinition = "TEXT")
    private String acceptanceCriteria;

    @Column(nullable = false)
    private Integer priority = 3;

    /** 故事牵头人（User.id，可空）。 */
    private Long leader;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private SourceEnum source = SourceEnum.AI_GENERATED;

    /** 业务版本号（从 1 开始）。<b>不可加 @Version</b>。 */
    @Column(nullable = false)
    private Integer version = 1;

    /** 是否为当前版。 */
    @Column(nullable = false)
    private Boolean active = Boolean.TRUE;

    /** 被新版本取代的时间。 */
    private Instant supersededAt;

    /** 产出该版本的生成任务。 */
    private Long generationTaskId;

    /** 跨版本匹配锚点 = 标题归一化。 */
    @Column(length = 160)
    private String carryKey;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();

    /** 当前版判定（null 视作当前版）。 */
    public boolean isActiveVersion() {
        return !Boolean.FALSE.equals(active);
    }
}
