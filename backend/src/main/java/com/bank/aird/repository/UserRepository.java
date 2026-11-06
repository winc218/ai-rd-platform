package com.bank.aird.repository;

import com.bank.aird.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByUsername(String username);
    boolean existsByUsername(String username);

    /** 按主角色查用户（催办抄送管理员用）。 */
    List<User> findByRole(String role);
}
