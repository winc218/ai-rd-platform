package com.bank.aird.repository;

import com.bank.aird.entity.RoleMenu;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RoleMenuRepository extends JpaRepository<RoleMenu, Long> {
    List<RoleMenu> findByRoleId(Long roleId);
    List<RoleMenu> findByRoleIdIn(List<Long> roleIds);
    List<RoleMenu> findByMenuId(Long menuId);
    void deleteByRoleId(Long roleId);
    boolean existsByMenuId(Long menuId);
}
