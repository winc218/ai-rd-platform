package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.service.RoleMenuService;
import com.bank.aird.service.RoleService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 角色管理 + 角色权限配置（仅平台管理员）。
 */
@RestController
@RequestMapping("/api/v1/roles")
public class RoleController extends BaseController {

    private final RoleService roleService;
    private final RoleMenuService roleMenuService;

    public RoleController(RoleService roleService, RoleMenuService roleMenuService) {
        this.roleService = roleService;
        this.roleMenuService = roleMenuService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('role:manage')")
    public ApiResponse<List<Map<String, Object>>> list() {
        return ApiResponse.ok(roleService.list());
    }

    @PostMapping
    @PreAuthorize("hasAuthority('role:manage')")
    public ApiResponse<Object> create(@RequestBody Map<String, String> body) {
        return ApiResponse.ok(roleService.create(body.get("code"), body.get("name"), body.get("description")));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('role:manage')")
    public ApiResponse<Object> update(@PathVariable Long id, @RequestBody Map<String, String> body) {
        return ApiResponse.ok(roleService.update(id, body.get("name"), body.get("description")));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('role:manage')")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        roleService.delete(id);
        return ApiResponse.ok();
    }

    @PutMapping("/{id}/status")
    @PreAuthorize("hasAuthority('role:manage')")
    public ApiResponse<Void> setStatus(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        roleService.setActive(id, Boolean.TRUE.equals(body.get("active")));
        return ApiResponse.ok();
    }

    /** 查该角色已授权权限点 ID 集合（配置树回显）。 */
    @GetMapping("/{id}/menus")
    @PreAuthorize("hasAuthority('role:manage')")
    public ApiResponse<List<Long>> roleMenus(@PathVariable Long id) {
        return ApiResponse.ok(roleMenuService.menuIdsOf(id));
    }

    /** 保存角色权限（全量覆盖 + 父节点自动补全）。 */
    @PostMapping("/{id}/menus")
    @PreAuthorize("hasAuthority('role:assign-menu')")
    public ApiResponse<Void> saveRoleMenus(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        roleMenuService.saveRoleMenus(id, UserController.toLongList(body.get("menuIds")));
        return ApiResponse.ok();
    }
}
