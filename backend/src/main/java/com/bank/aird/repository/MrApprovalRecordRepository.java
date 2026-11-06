package com.bank.aird.repository;

import com.bank.aird.entity.MrApprovalRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * approve 回查记录仓储（只追加不可改）。
 */
public interface MrApprovalRecordRepository extends JpaRepository<MrApprovalRecord, Long> {

    List<MrApprovalRecord> findByCodeGenTaskIdOrderByDetectedAtDesc(Long codeGenTaskId);

    /** 去重键是否已存在（双通道并发去重，P2-2）。 */
    boolean existsByDedupKey(String dedupKey);
}
