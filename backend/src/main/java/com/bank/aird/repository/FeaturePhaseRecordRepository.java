package com.bank.aird.repository;

import com.bank.aird.entity.FeaturePhaseRecord;
import com.bank.aird.enums.SubmitTestStatus;
import com.bank.aird.enums.UatStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FeaturePhaseRecordRepository extends JpaRepository<FeaturePhaseRecord, Long> {
    Optional<FeaturePhaseRecord> findByFeatureId(Long featureId);
    List<FeaturePhaseRecord> findByRequirementId(Long requirementId);
    List<FeaturePhaseRecord> findBySubmitTestStatus(SubmitTestStatus status);
    List<FeaturePhaseRecord> findBySubmitTestStatusAndUatStatus(SubmitTestStatus s, UatStatus u);
    List<FeaturePhaseRecord> findByUatStatus(UatStatus status);
}
