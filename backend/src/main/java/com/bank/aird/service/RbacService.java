package com.bank.aird.service;

import com.bank.aird.entity.Menu;
import com.bank.aird.entity.RoleMenu;
import com.bank.aird.entity.UserRole;
import com.bank.aird.enums.MenuType;
import com.bank.aird.repository.MenuRepository;
import com.bank.aird.repository.RoleMenuRepository;
import com.bank.aird.repository.RoleRepository;
import com.bank.aird.repository.UserRoleRepository;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/**
 * RBAC 权限聚合：user_role → role_menu → menu.permission_code 并集 + 可见菜单树组装。
 */
@Service
public class RbacService {

    private final UserRoleRepository userRoleRepository;
    private final RoleMenuRepository roleMenuRepository;
    private final MenuRepository menuRepository;
    private final RoleRepository roleRepository;

    public RbacService(UserRoleRepository userRoleRepository,
                       RoleMenuRepository roleMenuRepository,
                       MenuRepository menuRepository,
                       RoleRepository roleRepository) {
        this.userRoleRepository = userRoleRepository;
        this.roleMenuRepository = roleMenuRepository;
        this.menuRepository = menuRepository;
        this.roleRepository = roleRepository;
    }

    /** 用户角色编码集合。 */
    public Set<String> roleCodesOf(Long userId) {
        List<Long> roleIds = userRoleRepository.findByUserId(userId).stream()
                .map(UserRole::getRoleId).toList();
        if (roleIds.isEmpty()) {
            return Set.of();
        }
        return roleRepository.findAllById(roleIds).stream()
                .filter(r -> Boolean.TRUE.equals(r.getActive()))
                .map(com.bank.aird.entity.Role::getCode)
                .collect(Collectors.toSet());
    }

    /** 用户全部权限点（多角色并集，含 MENU 与 BUTTON 的 permissionCode）。 */
    public Set<String> permissionsOf(Long userId) {
        List<Long> roleIds = userRoleRepository.findByUserId(userId).stream()
                .map(UserRole::getRoleId).toList();
        if (roleIds.isEmpty()) {
            return Set.of();
        }
        Set<Long> activeRoleIds = roleRepository.findAllById(roleIds).stream()
                .filter(r -> Boolean.TRUE.equals(r.getActive()))
                .map(com.bank.aird.entity.Role::getId)
                .collect(Collectors.toSet());
        if (activeRoleIds.isEmpty()) {
            return Set.of();
        }
        List<Long> menuIds = roleMenuRepository.findByRoleIdIn(new ArrayList<>(activeRoleIds)).stream()
                .map(RoleMenu::getMenuId).distinct().toList();
        if (menuIds.isEmpty()) {
            return Set.of();
        }
        return menuRepository.findByIdIn(menuIds).stream()
                .map(Menu::getPermissionCode)
                .collect(Collectors.toSet());
    }

    /** 用户可见菜单树（仅 MENU 节点，按 parentId 组装、sort 排序）。 */
    public List<Map<String, Object>> menuTreeOf(Long userId) {
        Set<String> permissions = permissionsOf(userId);
        List<Menu> all = menuRepository.findAllByOrderBySortAsc();
        List<Menu> visibleMenus = all.stream()
                .filter(m -> m.getType() == MenuType.MENU)
                .filter(m -> permissions.contains(m.getPermissionCode()))
                .toList();
        Map<Long, Map<String, Object>> nodeMap = new LinkedHashMap<>();
        for (Menu m : visibleMenus) {
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", m.getId());
            node.put("parentId", m.getParentId());
            node.put("name", m.getName());
            node.put("path", m.getPath());
            node.put("icon", m.getIcon());
            node.put("sort", m.getSort());
            node.put("visible", m.getVisible());
            node.put("children", new ArrayList<>());
            nodeMap.put(m.getId(), node);
        }
        List<Map<String, Object>> roots = new ArrayList<>();
        for (Menu m : visibleMenus) {
            Map<String, Object> node = nodeMap.get(m.getId());
            if (m.getParentId() != null && nodeMap.containsKey(m.getParentId())) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> children =
                        (List<Map<String, Object>>) nodeMap.get(m.getParentId()).get("children");
                children.add(node);
            } else {
                roots.add(node);
            }
        }
        return roots;
    }

    /** 当前用户是否拥有某权限点。 */
    public boolean hasPermission(Long userId, String permissionCode) {
        return permissionsOf(userId).contains(permissionCode);
    }
}
