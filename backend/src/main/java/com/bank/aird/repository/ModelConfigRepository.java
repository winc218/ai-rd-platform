package com.bank.aird.repository;

import com.bank.aird.entity.ModelConfig;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ModelConfigRepository extends JpaRepository<ModelConfig, Long> {
    Optional<ModelConfig> findByDefaultFlagTrue();
}
