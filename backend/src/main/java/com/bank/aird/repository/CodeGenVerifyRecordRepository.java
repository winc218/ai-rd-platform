package com.bank.aird.repository;

import com.bank.aird.entity.CodeGenVerifyRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 代码生成回查记录仓储。
 */
public interface CodeGenVerifyRecordRepository extends JpaRepository<CodeGenVerifyRecord, Long> {

    List<CodeGenVerifyRecord> findByCodeGenTaskIdOrderByVerifyTimeDesc(Long codeGenTaskId);
}
