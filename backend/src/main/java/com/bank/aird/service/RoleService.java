package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Role;
import com.bank.aird.enums.RoleType;
import com.bank.aird.repository.RoleRepository;
import com.bank.aird.repository.RoleMenuRepository;
import com.bank.aird.repository.UserRoleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 角色管理：CRUD + 内置角色保护 + 删除校验 UserRole 引用。
 */
@Service
public class RoleService {

    private final RoleRepository roleRepository;
    private final UserRoleRepository userRoleRepository;
    private final RoleMenuRepository roleMenuRepository;
    private final IdGenerator idGenerator;

    public RoleService(RoleRepository roleRepository, UserRoleRepository userRoleRepository,
                       RoleMenuRepository roleMenuRepository, IdGenerator idGenerator) {
        this.roleRepository = roleRepository;
        this.userRoleRepository = userRoleRepository;
        this.roleMenuRepository = roleMenuRepository;
        this.idGenerator = idGenerator;
    }

    public List<Map<String, Object>> list() {
        return roleRepository.findAll().stream()
                .sorted((a, b) -> Integer.compare(a.getSort(), b.getSort()))
                .map(r -> {
                    Map<String, Object> vo = new LinkedHashMap<String, Object>();
                    vo.put("id", r.getId());
                    vo.put("code", r.getCode());
                    vo.put("name", r.getName());
                    vo.put("type", r.getType());
                    vo.put("description", r.getDescription());
                    vo.put("builtin", r.getBuiltin());
                    vo.put("active", r.getActive());
                    vo.put("sort", r.getSort());
                    vo.put("userCount", userRoleRepository.findByRoleId(r.getId()).size());
                    vo.put("permissionCount", roleMenuRepository.findByRoleId(r.getId()).size());
                    return vo;
                }).toList();
    }

    @Transactional
    public Role create(String code, String name, String description) {
        if (roleRepository.existsByCode(code)) {
            throw BusinessException.conflict("角色编码已存在：" + code);
        }
        Role r = new Role();
        r.setId(idGenerator.nextId());
        r.setCode(code);
        r.setName(name);
        r.setDescription(description);
        r.setType(RoleType.CUSTOM);
        r.setBuiltin(false);
        r.setActive(true);
        r.setSort(100);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return roleRepository.save(r);
    }

    @Transactional
    public Role update(Long id, String name, String description) {
        Role r = getOrThrow(id);
        if (name != null) r.setName(name);
        if (description != null) r.setDescription(description);
        r.setUpdatedAt(Instant.now());
        return roleRepository.save(r);
    }

    /** 删除：内置角色拒绝；仍有用户引用返回 409。 */
    @Transactional
    public void delete(Long id) {
        Role r = getOrThrow(id);
        if (Boolean.TRUE.equals(r.getBuiltin())) {
            throw new BusinessException(400, "内置预设角色不可删除");
        }
        if (userRoleRepository.existsByRoleId(id)) {
            throw BusinessException.conflict("该角色下仍有用户关联，无法删除");
        }
        roleMenuRepository.deleteByRoleId(id);
        roleRepository.delete(r);
    }

    @Transactional
    public void setActive(Long id, boolean active) {
        Role r = getOrThrow(id);
        r.setActive(active);
        r.setUpdatedAt(Instant.now());
        roleRepository.save(r);
    }

    public Role getOrThrow(Long id) {
        return roleRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("角色不存在: " + id));
    }
}
