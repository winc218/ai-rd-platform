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
    long countByArchived(Boolean archived);
    long countByPlanId(Long planId);
}
