package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 用户-角色关联（多对多，权限点取并集）。
 */
@Data
@Entity
@Table(name = "user_role")
public class UserRole {
    @Id
    private Long id;

    @Column(nullable = false)
    private Long userId;

    @Column(nullable = false)
    private Long roleId;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();
}
