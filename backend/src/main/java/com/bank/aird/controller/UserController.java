package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.entity.User;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.UserService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 用户管理（仅平台管理员）。
 */
@RestController
@RequestMapping("/api/v1/users")
public class UserController extends BaseController {

    private final UserService userService;
    private final AuditLogService auditLogService;

    public UserController(UserService userService, AuditLogService auditLogService) {
        this.userService = userService;
        this.auditLogService = auditLogService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('user:manage')")
    public ApiResponse<List<Map<String, Object>>> list() {
        return ApiResponse.ok(userService.list());
    }

    /** 平台用户下拉（牵头人选择器，登录即可用）。 */
    @GetMapping("/options")
    public ApiResponse<List<Map<String, Object>>> options() {
        return ApiResponse.ok(userService.options());
    }

    @PostMapping
    @PreAuthorize("hasAuthority('user:manage')")
    public ApiResponse<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        User u = userService.create(
                (String) body.get("username"), (String) body.get("name"),
                (String) body.getOrDefault("password", "Init@123"),
                (String) body.get("email"), (String) body.get("phone"),
                (String) body.get("department"),
                toLongList(body.get("roleIds")));
        auditLogService.log(null, currentUserId(), currentUser().getName(), "USER_CREATE",
                null, null, Map.of("username", u.getUsername()));
        return ApiResponse.ok(userService.toVO(u));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('user:manage')")
    public ApiResponse<Map<String, Object>> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        User u = userService.update(id, (String) body.get("name"), (String) body.get("email"),
                (String) body.get("phone"), (String) body.get("department"));
        return ApiResponse.ok(userService.toVO(u));
    }

    @PutMapping("/{id}/roles")
    @PreAuthorize("hasAuthority('user:manage')")
    public ApiResponse<Void> assignRoles(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        userService.assignRoles(id, toLongList(body.get("roleIds")));
        auditLogService.log(null, currentUserId(), currentUser().getName(), "USER_ASSIGN_ROLE",
                null, null, Map.of("userId", id, "roleIds", String.valueOf(body.get("roleIds"))));
        return ApiResponse.ok();
    }

    @PutMapping("/{id}/status")
    @PreAuthorize("hasAuthority('user:manage')")
    public ApiResponse<Void> setStatus(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        userService.setActive(id, Boolean.TRUE.equals(body.get("active")));
        return ApiResponse.ok();
    }

    @PutMapping("/{id}/reset-password")
    @PreAuthorize("hasAuthority('user:manage')")
    public ApiResponse<Void> resetPassword(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        userService.resetPassword(id, (String) body.getOrDefault("password", "Init@123"));
        auditLogService.log(null, currentUserId(), currentUser().getName(), "USER_RESET_PASSWORD",
                null, null, Map.of("userId", id));
        return ApiResponse.ok();
    }

    @SuppressWarnings("unchecked")
    static List<Long> toLongList(Object obj) {
        if (obj == null) {
            return List.of();
        }
        return ((List<Object>) obj).stream().map(o -> ((Number) o).longValue()).toList();
    }
}
