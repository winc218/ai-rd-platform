package com.bank.aird.repository;

import com.bank.aird.entity.AppMeta;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/**
 * 应用元数据仓储（key/value）。
 */
public interface AppMetaRepository extends JpaRepository<AppMeta, String> {

    /**
     * 按键查询元数据。
     *
     * @param metaKey 元数据键（如 {@code demo.seed.disabled}）
     * @return 存在则返回对应记录
     */
    Optional<AppMeta> findByMetaKey(String metaKey);
}
