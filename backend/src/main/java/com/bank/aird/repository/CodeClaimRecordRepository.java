package com.bank.aird.repository;

import com.bank.aird.entity.CodeClaimRecord;
import com.bank.aird.enums.ClaimStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 认领记录仓储。
 */
public interface CodeClaimRecordRepository extends JpaRepository<CodeClaimRecord, Long> {

    Optional<CodeClaimRecord> findByCodeGenTaskId(Long codeGenTaskId);

    List<CodeClaimRecord> findByClaimStatus(ClaimStatus claimStatus);

    List<CodeClaimRecord> findByRequirementId(Long requirementId);
}
