package com.bank.aird.repository;

import com.bank.aird.entity.TestReport;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface TestReportRepository extends JpaRepository<TestReport, Long> {
    Optional<TestReport> findTopByRequirementIdOrderByVersionDesc(Long requirementId);
}
