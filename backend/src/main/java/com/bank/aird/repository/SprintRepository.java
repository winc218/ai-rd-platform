package com.bank.aird.repository;

import com.bank.aird.entity.Sprint;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface SprintRepository extends JpaRepository<Sprint, Long> {
    Optional<Sprint> findByCode(String code);
    boolean existsByCode(String code);
}
