package com.bank.aird.repository;

import com.bank.aird.entity.ClaimRemindRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 催办记录仓储（幂等键唯一）。
 */
public interface ClaimRemindRecordRepository extends JpaRepository<ClaimRemindRecord, Long> {

    Optional<ClaimRemindRecord> findByDedupKey(String dedupKey);

    boolean existsByDedupKey(String dedupKey);

    List<ClaimRemindRecord> findByCodeGenTaskId(Long codeGenTaskId);
}
