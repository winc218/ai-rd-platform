package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.service.MenuService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 菜单权限（树形权限点查询，仅平台管理员）。
 */
@RestController
@RequestMapping("/api/v1/menus")
public class MenuController extends BaseController {

    private final MenuService menuService;

    public MenuController(MenuService menuService) {
        this.menuService = menuService;
    }

    /** 全量菜单/按钮权限点树（角色权限配置树）。 */
    @GetMapping("/tree")
    @PreAuthorize("hasAuthority('menu:config') or hasAuthority('role:manage')")
    public ApiResponse<List<Map<String, Object>>> tree() {
        return ApiResponse.ok(menuService.fullTree());
    }
}
