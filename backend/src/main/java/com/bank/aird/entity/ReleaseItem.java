package com.bank.aird.entity;

import com.bank.aird.enums.ItemTypeEnum;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 投产项（三层级：需求→特性→用户故事，parentId 自关联；逐项删除与批量加入解耦）。
 */
@Data
@Entity
@Table(name = "release_item")
public class ReleaseItem {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long releasePlanId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ItemTypeEnum itemType;

    /** 对应层级对象 ID（Requirement/Feature/UserStory）。 */
    @Column(nullable = false)
    private Long itemId;

    @Column(nullable = false, length = 256)
    private String itemName;

    private Long parentId;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();
}
