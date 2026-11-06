package com.bank.aird.repository;

import com.bank.aird.entity.ExportRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ExportRecordRepository extends JpaRepository<ExportRecord, Long> {
    List<ExportRecord> findByScopeTypeAndScopeIdOrderByVersionDesc(String scopeType, Long scopeId);
    Optional<ExportRecord> findTopByScopeTypeAndScopeIdOrderByVersionDesc(String scopeType, Long scopeId);
}
