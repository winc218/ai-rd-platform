package com.bank.aird.repository;

import com.bank.aird.entity.StageBlockRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface StageBlockRecordRepository extends JpaRepository<StageBlockRecord, Long> {
    List<StageBlockRecord> findByRequirementIdOrderByCreatedAtDesc(Long requirementId);
    Optional<StageBlockRecord> findTopByRequirementIdAndActionIsNullOrderByCreatedAtDesc(Long requirementId);
}
