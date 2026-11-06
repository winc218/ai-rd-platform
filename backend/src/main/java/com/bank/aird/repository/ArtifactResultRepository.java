package com.bank.aird.repository;

import com.bank.aird.entity.ArtifactResult;
import com.bank.aird.enums.MergedStageEnum;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ArtifactResultRepository extends JpaRepository<ArtifactResult, Long> {
    List<ArtifactResult> findByRequirementIdAndStageOrderByUserStoryIdAscFileNameAsc(Long requirementId, MergedStageEnum stage);
    List<ArtifactResult> findByRequirementIdAndStage(Long requirementId, MergedStageEnum stage);
    Optional<ArtifactResult> findByRequirementIdAndStageAndUserStoryIdAndFileName(
            Long requirementId, MergedStageEnum stage, Long userStoryId, String fileName);
    void deleteByRequirementId(Long requirementId);
}
