package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.service.AuthService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 认证：登录 + 权限点下发。
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController extends BaseController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public ApiResponse<Map<String, Object>> login(@RequestBody Map<String, String> body) {
        return ApiResponse.ok(authService.login(body.get("username"), body.get("password")));
    }

    /** 当前用户权限点（菜单树 + 按钮权限点，前端渲染依据）。 */
    @GetMapping("/permissions")
    public ApiResponse<Map<String, Object>> permissions() {
        return ApiResponse.ok(authService.permissions(currentUserId()));
    }
}
