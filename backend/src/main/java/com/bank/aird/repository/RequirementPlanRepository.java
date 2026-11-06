package com.bank.aird.repository;

import com.bank.aird.entity.RequirementPlan;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface RequirementPlanRepository extends JpaRepository<RequirementPlan, Long> {
    Optional<RequirementPlan> findByPlanCode(String planCode);
    boolean existsByPlanCode(String planCode);
}
