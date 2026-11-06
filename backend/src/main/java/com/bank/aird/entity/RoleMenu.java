package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 角色-权限点关联（唯一约束 role_id+menu_id）。
 */
@Data
@Entity
@Table(name = "role_menu")
public class RoleMenu {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long roleId;

    @Column(nullable = false)
    private Long menuId;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();
}
