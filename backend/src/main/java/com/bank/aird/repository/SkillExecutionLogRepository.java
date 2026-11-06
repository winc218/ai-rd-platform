package com.bank.aird.repository;

import com.bank.aird.entity.SkillExecutionLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SkillExecutionLogRepository extends JpaRepository<SkillExecutionLog, Long> {
    List<SkillExecutionLog> findByRequirementIdOrderByIdAsc(Long requirementId);
    boolean existsBySkillVersionId(Long skillVersionId);
}
