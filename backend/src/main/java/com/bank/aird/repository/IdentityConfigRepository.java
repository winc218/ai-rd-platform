package com.bank.aird.repository;

import com.bank.aird.entity.IdentityConfig;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * Git 邮箱后缀白名单仓储（单行表 {@code identity_config}，主键固定 1）。
 *
 * <p>只做「读那一行 / 存那一行」；归一化与合法性校验属服务层职责。</p>
 */
@Repository
public interface IdentityConfigRepository extends JpaRepository<IdentityConfig, Integer> {
}
