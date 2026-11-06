package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.Menu;
import com.bank.aird.repository.MenuRepository;
import com.bank.aird.repository.RoleMenuRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 菜单/按钮权限点服务：全量树查询（角色权限配置树）。
 */
@Service
public class MenuService {

    private final MenuRepository menuRepository;
    private final RoleMenuRepository roleMenuRepository;

    public MenuService(MenuRepository menuRepository, RoleMenuRepository roleMenuRepository) {
        this.menuRepository = menuRepository;
        this.roleMenuRepository = roleMenuRepository;
    }

    /** 全量权限点树（MENU + BUTTON，按 parentId 组装）。 */
    public List<Map<String, Object>> fullTree() {
        List<Menu> all = menuRepository.findAllByOrderBySortAsc();
        Map<Long, Map<String, Object>> nodeMap = new LinkedHashMap<>();
        for (Menu m : all) {
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", m.getId());
            node.put("parentId", m.getParentId());
            node.put("name", m.getName());
            node.put("type", m.getType().name());
            node.put("permissionCode", m.getPermissionCode());
            node.put("path", m.getPath());
            node.put("sort", m.getSort());
            node.put("children", new ArrayList<>());
            nodeMap.put(m.getId(), node);
        }
        List<Map<String, Object>> roots = new ArrayList<>();
        for (Menu m : all) {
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

    public Menu getOrThrow(Long id) {
        return menuRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("权限点不存在: " + id));
    }
}
