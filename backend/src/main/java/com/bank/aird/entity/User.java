package com.bank.aird.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * 平台用户。role 为「主角色」（兼容），权限以 user_role 多角色并集为准。
 */
@Data
@Entity
@Table(name = "users")
public class User {
    @Id
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String username;

    @Column(nullable = false, length = 128)
    private String passwordHash;

    @Column(nullable = false, length = 64)
    private String name;

    private String email;
    private String phone;
    private String department;

    // ---------- Git 身份映射（v1.1 扩展，对齐 07 §15.2.1 / PRD §4L.3） ----------

    /** Git 提交人姓名（真实姓名，如「张三」；参与代码生成时必填）。 */
    @Column(length = 128)
    private String gitName;

    /** Git 提交人邮箱（须真实企业邮箱，全局唯一；参与代码生成时必填）。 */
    @Column(unique = true, length = 256)
    private String gitEmail;

    /** 邮箱域校验是否通过（默认 false）。 */
    @Column(nullable = false)
    private Boolean gitEmailVerified = false;

    /** GitLab 用户名/用户 ID（approve 归属核对用）。 */
    @Column(length = 128)
    private String gitAccountRef;

    /** 主角色编码（Role.code），兼容历史逻辑。 */
    @Column(nullable = false, length = 32)
    private String role;

    @Column(nullable = false)
    private Boolean active = true;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
