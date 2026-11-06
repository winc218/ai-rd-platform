package com.bank.aird.repository;

import com.bank.aird.entity.UserRole;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface UserRoleRepository extends JpaRepository<UserRole, Long> {
    List<UserRole> findByUserId(Long userId);
    List<UserRole> findByRoleId(Long roleId);
    void deleteByUserId(Long userId);
    boolean existsByRoleId(Long roleId);
}
