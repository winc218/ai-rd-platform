package com.bank.aird.repository;

import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.enums.AcStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AcceptanceCriteriaRepository extends JpaRepository<AcceptanceCriteria, Long> {
    List<AcceptanceCriteria> findByUserStoryIdOrderByCodeAsc(Long userStoryId);
    long countByUserStoryId(Long userStoryId);
    long countByUserStoryIdAndStatus(Long userStoryId, AcStatus status);
    void deleteByUserStoryId(Long userStoryId);
}
