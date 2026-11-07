package com.bank.aird.repository;

import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.RequirementStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RequirementRepository extends JpaRepository<Requirement, Long> {
    Optional<Requirement> findByCode(String code);
    List<Requirement> findByPlanId(Long planId);
    List<Requirement> findByStatus(RequirementStatus status);
    List<Requirement> findByStatusIn(List<RequirementStatus> statuses);
    List<Requirement> findByArchived(Boolean archived);

    /** 未归档 + 指定状态（处方 2：selectableTree 只取已完成需求，少扫全表）。 */
    List<Requirement> findByArchivedAndStatus(Boolean archived, RequirementStatus status);

    long countByArchived(Boolean archived);
    long countByPlanId(Long planId);
}
