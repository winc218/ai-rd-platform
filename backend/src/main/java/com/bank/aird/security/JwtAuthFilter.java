package com.bank.aird.security;

import com.bank.aird.service.RbacService;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * JWT 鉴权过滤器：解析 Bearer token，装载「主角色 ROLE_* + 权限点 authority」到 SecurityContext。
 * 权限点按请求实时从 RBAC（user_role → role_menu → menu）加载，角色切换即时生效。
 */
@Component
public class JwtAuthFilter extends OncePerRequestFilter {

    private final JwtUtil jwtUtil;
    private final RbacService rbacService;

    public JwtAuthFilter(JwtUtil jwtUtil, RbacService rbacService) {
        this.jwtUtil = jwtUtil;
        this.rbacService = rbacService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = resolveToken(request);
        if (token != null) {
            try {
                Claims claims = jwtUtil.parseToken(token);
                String username = claims.getSubject();
                String role = claims.get("role", String.class);
                Number uidNum = claims.get("uid", Number.class);
                Long uid = uidNum == null ? null : uidNum.longValue();
                List<SimpleGrantedAuthority> authorities = new ArrayList<>();
                authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
                if (uid != null) {
                    Set<String> permissions = rbacService.permissionsOf(uid);
                    permissions.forEach(p -> authorities.add(new SimpleGrantedAuthority(p)));
                }
                UserPrincipal principal = new UserPrincipal(uid, username, role);
                UsernamePasswordAuthenticationToken auth =
                        new UsernamePasswordAuthenticationToken(principal, null, authorities);
                SecurityContextHolder.getContext().setAuthentication(auth);
            } catch (Exception ignored) {
                // 无效/过期 token：保持未认证，由 Security 拦截
            }
        }
        chain.doFilter(request, response);
    }

    /**
     * 取请求中的令牌。
     *
     * <p>优先 {@code X-Aird-Token}，其次 {@code Authorization: Bearer}。
     * 之所以需要备用头：平台分享网关/部分企业反向代理会用自己的令牌<b>覆盖</b>
     * {@code Authorization}，导致本系统签发的 JWT 丢失。内网直连部署仍走标准
     * {@code Authorization}，行为完全不变；只有显式带了 {@code X-Aird-Token} 时才使用它。
     *
     * @return 令牌原文；两个头都没有时返回 null
     */
    private String resolveToken(HttpServletRequest request) {
        String alt = request.getHeader("X-Aird-Token");
        if (alt != null && !alt.isBlank()) {
            return alt.startsWith("Bearer ") ? alt.substring(7).trim() : alt.trim();
        }
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            return header.substring(7);
        }
        return null;
    }
}
