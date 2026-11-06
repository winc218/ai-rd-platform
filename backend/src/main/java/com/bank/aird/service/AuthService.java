package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.User;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.security.JwtUtil;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 认证服务：登录签发 JWT + 当前用户权限点下发。
 */
@Service
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final RbacService rbacService;

    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder,
                       JwtUtil jwtUtil, RbacService rbacService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtUtil = jwtUtil;
        this.rbacService = rbacService;
    }

    /** 登录：校验账号密码与用户启停，签发 JWT。 */
    public Map<String, Object> login(String username, String password) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new BusinessException(401, "账号或密码错误"));
        if (!Boolean.TRUE.equals(user.getActive())) {
            throw new BusinessException(403, "该账号已被停用，请联系平台管理员");
        }
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new BusinessException(401, "账号或密码错误");
        }
        String token = jwtUtil.generateToken(user.getId(), user.getUsername(), user.getRole());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("token", token);
        result.put("user", userInfo(user));
        return result;
    }

    /** 当前用户信息（不含密码）。 */
    public Map<String, Object> userInfo(User user) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("id", user.getId());
        info.put("username", user.getUsername());
        info.put("name", user.getName());
        info.put("role", user.getRole());
        info.put("department", user.getDepartment());
        info.put("email", user.getEmail());
        info.put("roles", List.copyOf(rbacService.roleCodesOf(user.getId())));
        return info;
    }

    /** 当前用户权限点下发：{roles, permissions, menus}。 */
    public Map<String, Object> permissions(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> BusinessException.notFound("用户不存在"));
        Map<String, Object> result = new LinkedHashMap<>();
        Set<String> roleCodes = rbacService.roleCodesOf(userId);
        result.put("user", userInfo(user));
        result.put("roles", List.copyOf(roleCodes));
        result.put("permissions", List.copyOf(rbacService.permissionsOf(userId)));
        result.put("menus", rbacService.menuTreeOf(userId));
        return result;
    }
}
