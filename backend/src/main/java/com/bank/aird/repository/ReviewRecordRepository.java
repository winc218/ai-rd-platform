package com.bank.aird.repository;

import com.bank.aird.entity.ReviewRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ReviewRecordRepository extends JpaRepository<ReviewRecord, Long> {
    List<ReviewRecord> findByRequirementIdOrderByCreatedAtDesc(Long requirementId);
    Optional<ReviewRecord> findTopByRequirementIdOrderByCreatedAtDesc(Long requirementId);
}
