package com.bank.aird.service;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Menu;
import com.bank.aird.entity.RoleMenu;
import com.bank.aird.enums.MenuType;
import com.bank.aird.repository.MenuRepository;
import com.bank.aird.repository.RoleMenuRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 角色-权限点配置：全量覆盖保存 + 父节点自动补全（勾选 BUTTON 自动授权祖先 MENU）。
 */
@Service
public class RoleMenuService {

    private final RoleMenuRepository roleMenuRepository;
    private final MenuRepository menuRepository;
    private final IdGenerator idGenerator;

    public RoleMenuService(RoleMenuRepository roleMenuRepository, MenuRepository menuRepository,
                           IdGenerator idGenerator) {
        this.roleMenuRepository = roleMenuRepository;
        this.menuRepository = menuRepository;
        this.idGenerator = idGenerator;
    }

    /** 该角色已授权的权限点 ID 集合（配置树回显）。 */
    public List<Long> menuIdsOf(Long roleId) {
        return roleMenuRepository.findByRoleId(roleId).stream()
                .map(RoleMenu::getMenuId).toList();
    }

    /** 全量覆盖式保存（父节点自动补全）。 */
    @Transactional
    public void saveRoleMenus(Long roleId, List<Long> menuIds) {
        Set<Long> finalIds = new HashSet<>(menuIds);
        List<Menu> all = menuRepository.findAll();
        // 父节点自动补全：BUTTON 的祖先 MENU 必勾
        for (Menu m : all) {
            if (finalIds.contains(m.getId())) {
                Long parent = m.getParentId();
                while (parent != null) {
                    finalIds.add(parent);
                    Long finalParent = parent;
                    parent = all.stream().filter(x -> x.getId().equals(finalParent))
                            .findFirst().map(Menu::getParentId).orElse(null);
                }
            }
        }
        roleMenuRepository.deleteByRoleId(roleId);
        List<RoleMenu> links = new ArrayList<>();
        for (Long menuId : finalIds) {
            RoleMenu rm = new RoleMenu();
            rm.setId(idGenerator.nextId());
            rm.setRoleId(roleId);
            rm.setMenuId(menuId);
            links.add(rm);
        }
        roleMenuRepository.saveAll(links);
    }
}
