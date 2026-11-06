package com.bank.aird.repository;

import com.bank.aird.entity.CommitIdentitySnapshot;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/**
 * 提交身份快照仓储。
 */
public interface CommitIdentitySnapshotRepository extends JpaRepository<CommitIdentitySnapshot, Long> {

    Optional<CommitIdentitySnapshot> findFirstByCodeGenTaskIdOrderByIdDesc(Long codeGenTaskId);
}
