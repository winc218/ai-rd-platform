package com.bank.aird.repository;

import com.bank.aird.entity.Menu;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface MenuRepository extends JpaRepository<Menu, Long> {
    Optional<Menu> findByPermissionCode(String permissionCode);
    List<Menu> findAllByOrderBySortAsc();
    List<Menu> findByIdIn(List<Long> ids);
}
