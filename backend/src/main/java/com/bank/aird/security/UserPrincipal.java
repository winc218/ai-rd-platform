package com.bank.aird.security;

/**
 * 当前登录用户主体（从 JWT 解析而来）。
 */
public record UserPrincipal(Long id, String username, String role) {
}
