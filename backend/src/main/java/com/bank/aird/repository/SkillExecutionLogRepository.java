package com.bank.aird.repository;

import com.bank.aird.entity.SkillExecutionLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SkillExecutionLogRepository extends JpaRepository<SkillExecutionLog, Long> {
    List<SkillExecutionLog> findByRequirementIdOrderByIdAsc(Long requirementId);
    boolean existsBySkillVersionId(Long skillVersionId);

    /** v1.2：执行留痕分页（{@code GET /ai/executions}）。 */
    Page<SkillExecutionLog> findByRequirementId(Long requirementId, Pageable pageable);
}
