package com.bank.aird.repository;

import com.bank.aird.entity.CodegenConfig;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * 代码生成配置仓储（单行表 {@code codegen_config}，主键固定 1）。
 *
 * <p>只做「读那一行 / 存那一行 / 删那一行」；序列化与加密属服务层职责，
 * 仓储不接触明文密钥。</p>
 */
@Repository
public interface CodegenConfigRepository extends JpaRepository<CodegenConfig, Integer> {
}
