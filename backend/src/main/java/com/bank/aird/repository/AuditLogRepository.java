package com.bank.aird.repository;

import com.bank.aird.entity.AuditLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {
    List<AuditLog> findByRequirementIdOrderByCreatedAtDesc(Long requirementId);
    List<AuditLog> findAllByOrderByCreatedAtDesc();

    /**
     * 该需求是否留有指定动作的审计（门禁取「已执行确认交付设定」标记用）。
     *
     * <p>用 {@code exists} 而非拉全量审计行：④ 门禁现在也会在阻断放行时执行，
     * 不能每次都把该需求的审计全表扫描到内存里。</p>
     */
    boolean existsByRequirementIdAndAction(Long requirementId, String action);
}
