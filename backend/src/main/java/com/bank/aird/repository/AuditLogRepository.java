package com.bank.aird.repository;

import com.bank.aird.entity.AuditLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {
    List<AuditLog> findByRequirementIdOrderByCreatedAtDesc(Long requirementId);
    List<AuditLog> findAllByOrderByCreatedAtDesc();
}
