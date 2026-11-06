package com.bank.aird.repository;

import com.bank.aird.entity.SpecDocument;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface SpecDocumentRepository extends JpaRepository<SpecDocument, Long> {
    Optional<SpecDocument> findTopByRequirementIdOrderByVersionDesc(Long requirementId);
}
