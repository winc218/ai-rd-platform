package com.bank.aird.repository;

import com.bank.aird.entity.ReleasePlan;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ReleasePlanRepository extends JpaRepository<ReleasePlan, Long> {
    Optional<ReleasePlan> findByReleaseCode(String releaseCode);
    boolean existsByReleaseCode(String releaseCode);
}
