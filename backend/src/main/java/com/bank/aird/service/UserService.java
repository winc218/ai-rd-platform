package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Role;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserRole;
import com.bank.aird.enums.RoleEnum;
import com.bank.aird.repository.RoleRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserRoleRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户管理：CRUD / 分配角色（事务内先删后插 + 同步主角色）/ 启停 / 重置密码。
 */
@Service
public class UserService {

    private final UserRepository userRepository;
    private final UserRoleRepository userRoleRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final IdGenerator idGenerator;

    public UserService(UserRepository userRepository, UserRoleRepository userRoleRepository,
                       RoleRepository roleRepository, PasswordEncoder passwordEncoder,
                       IdGenerator idGenerator) {
        this.userRepository = userRepository;
        this.userRoleRepository = userRoleRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
        this.idGenerator = idGenerator;
    }

    public List<Map<String, Object>> list() {
        return userRepository.findAll().stream().map(this::toVO).toList();
    }

    public Map<String, Object> toVO(User u) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", u.getId());
        vo.put("username", u.getUsername());
        vo.put("name", u.getName());
        vo.put("email", u.getEmail());
        vo.put("phone", u.getPhone());
        vo.put("department", u.getDepartment());
        vo.put("role", u.getRole());
        vo.put("active", u.getActive());
        vo.put("createdAt", u.getCreatedAt());
        List<Long> roleIds = userRoleRepository.findByUserId(u.getId()).stream()
                .map(UserRole::getRoleId).toList();
        vo.put("roleIds", roleIds);
        vo.put("roleNames", roleRepository.findAllById(roleIds).stream().map(Role::getName).toList());
        return vo;
    }

    @Transactional
    public User create(String username, String name, String password, String email,
                       String phone, String department, List<Long> roleIds) {
        if (userRepository.existsByUsername(username)) {
            throw BusinessException.conflict("账号已存在：" + username);
        }
        User u = new User();
        u.setId(idGenerator.nextId());
        u.setUsername(username);
        u.setName(name);
        u.setPasswordHash(passwordEncoder.encode(password));
        u.setEmail(email);
        u.setPhone(phone);
        u.setDepartment(department);
        u.setRole(RoleEnum.BUSINESS_OWNER.name());
        u.setActive(true);
        u.setCreatedAt(Instant.now());
        u.setUpdatedAt(Instant.now());
        userRepository.save(u);
        if (roleIds != null && !roleIds.isEmpty()) {
            assignRoles(u.getId(), roleIds);
        }
        return u;
    }

    @Transactional
    public User update(Long id, String name, String email, String phone, String department) {
        User u = getOrThrow(id);
        if (name != null) u.setName(name);
        if (email != null) u.setEmail(email);
        if (phone != null) u.setPhone(phone);
        if (department != null) u.setDepartment(department);
        u.setUpdatedAt(Instant.now());
        return userRepository.save(u);
    }

    /** 分配角色：事务内先删后插，同步主角色（取排序最前的角色）。 */
    @Transactional
    public void assignRoles(Long userId, List<Long> roleIds) {
        User u = getOrThrow(userId);
        userRoleRepository.deleteByUserId(userId);
        List<UserRole> links = new ArrayList<>();
        for (Long roleId : roleIds) {
            Role role = roleRepository.findById(roleId)
                    .orElseThrow(() -> BusinessException.notFound("角色不存在: " + roleId));
            UserRole ur = new UserRole();
            ur.setId(idGenerator.nextId());
            ur.setUserId(userId);
            ur.setRoleId(role.getId());
            links.add(ur);
        }
        userRoleRepository.saveAll(links);
        if (!roleIds.isEmpty()) {
            List<Role> roles = roleRepository.findAllById(roleIds);
            roles.sort((a, b) -> Integer.compare(a.getSort(), b.getSort()));
            u.setRole(roles.get(0).getCode());
            u.setUpdatedAt(Instant.now());
            userRepository.save(u);
        }
    }

    @Transactional
    public void setActive(Long id, boolean active) {
        User u = getOrThrow(id);
        u.setActive(active);
        u.setUpdatedAt(Instant.now());
        userRepository.save(u);
    }

    @Transactional
    public void resetPassword(Long id, String newPassword) {
        User u = getOrThrow(id);
        u.setPasswordHash(passwordEncoder.encode(newPassword));
        u.setUpdatedAt(Instant.now());
        userRepository.save(u);
    }

    public User getOrThrow(Long id) {
        return userRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("用户不存在: " + id));
    }

    /** 平台用户下拉（牵头人选择器等）。 */
    public List<Map<String, Object>> options() {
        return userRepository.findAll().stream()
                .filter(u -> Boolean.TRUE.equals(u.getActive()))
                .map(u -> {
                    Map<String, Object> m = new LinkedHashMap<String, Object>();
                    m.put("id", u.getId());
                    m.put("name", u.getName());
                    m.put("username", u.getUsername());
                    m.put("role", u.getRole());
                    return m;
                }).toList();
    }

    public String nameOf(Long userId) {
        if (userId == null) {
            return null;
        }
        return userRepository.findById(userId).map(User::getName).orElse(null);
    }
}
