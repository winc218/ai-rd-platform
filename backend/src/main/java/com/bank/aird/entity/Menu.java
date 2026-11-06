package com.bank.aird.entity;

import com.bank.aird.enums.MenuType;
import jakarta.persistence.*;
import lombok.Data;

/**
 * 菜单/按钮权限点（树形，parentId 自关联；MENU 与 BUTTON 均携带 permissionCode）。
 */
@Data
@Entity
@Table(name = "menu")
public class Menu {
    @Id
    private Long id;

    private Long parentId;

    @Column(nullable = false, length = 64)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private MenuType type;

    @Column(nullable = false, unique = true, length = 64)
    private String permissionCode;

    /** 仅 MENU 用：前端路由路径。 */
    private String path;

    /** 仅 MENU 用：图标标识。 */
    private String icon;

    @Column(nullable = false)
    private Integer sort = 0;

    @Column(nullable = false)
    private Boolean visible = true;
}
