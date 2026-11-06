package com.bank.aird.entity;

import com.bank.aird.enums.RoleType;
import jakarta.persistence.*;
import lombok.Data;

import java.time.Instant;

/**
 * 角色（预设 5 个 BUILTIN 不可删除 + 自定义 CUSTOM）。
 */
@Data
@Entity
@Table(name = "sys_role")
public class Role {
    @Id
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String code;

    @Column(nullable = false, length = 64)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RoleType type = RoleType.CUSTOM;

    private String description;

    @Column(nullable = false)
    private Boolean builtin = false;

    @Column(nullable = false)
    private Boolean active = true;

    @Column(nullable = false)
    private Integer sort = 0;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
