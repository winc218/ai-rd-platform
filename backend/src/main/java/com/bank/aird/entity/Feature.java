package com.bank.aird.entity;

import com.bank.aird.enums.SourceEnum;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 特性（=行内 PMP「实施单元」）。leader 为特性牵头人（User.id）。
 *
 * <p><b>版本化（④ 重生成）</b>：同一需求重生成时，旧版置 {@code active=false} +
 * {@code supersededAt}，新版以 {@code version+1} 新增，<b>禁止物理删除</b>。
 * {@code carryKey} 是跨版本匹配人工成果的锚点（标题归一化，惰性回填）。</p>
 *
 * <p>⚠ {@code version} 是<b>业务版本号</b>，严禁标注 {@code @jakarta.persistence.Version}，
 * 否则 Hibernate 会当作乐观锁版本位，与「新建 v(N+1) + 把 vN 置 inactive」的批量写冲突。</p>
 */
@Data
@Entity
@Table(name = "feature")
public class Feature {
    @Id
    private Long id;

    /** 特性编号 F-{requirementCode}-{seq}。 */
    @Column(nullable = false, unique = true, length = 192)
    private String code;

    @Column(nullable = false)
    private Long requirementId;

    @Column(nullable = false, length = 256)
    private String name;

    @Column(columnDefinition = "TEXT")
    private String description;

    /** 特性牵头人（User.id，可空）。 */
    private Long leader;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private SourceEnum source = SourceEnum.AI_GENERATED;

    /** 业务版本号（从 1 开始，每轮 ④ 重生成 +1）。<b>不可加 @Version</b>。 */
    @Column(nullable = false)
    private Integer version = 1;

    /** 是否为当前版（{@code findByRequirementId} 只返回 true 的行）。 */
    @Column(nullable = false)
    private Boolean active = Boolean.TRUE;

    /** 被新版本取代的时间（active=false 时非空）。 */
    private Instant supersededAt;

    /** 产出该版本的生成任务（历史数据为空）。 */
    private Long generationTaskId;

    /** 跨版本匹配锚点 = 标题归一化（历史数据为空，读取时惰性回算）。 */
    @Column(length = 160)
    private String carryKey;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();

    /** 当前版判定（null 视作当前版，兼容未显式赋值的构造路径）。 */
    public boolean isActiveVersion() {
        return !Boolean.FALSE.equals(active);
    }
}
