package com.bank.aird.repository;

import com.bank.aird.entity.CodeGenVerifyRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

/**
 * 代码生成回查记录仓储。
 */
public interface CodeGenVerifyRecordRepository extends JpaRepository<CodeGenVerifyRecord, Long> {

    List<CodeGenVerifyRecord> findByCodeGenTaskIdOrderByVerifyTimeDesc(Long codeGenTaskId);

    /**
     * 一批生成任务的全部校验记录（依据选择器用：按需求的所有任务一次取回，避免逐任务查询）。
     *
     * <p>排序「校验时间倒序」是给选择器的默认顺序，不是判定顺序——判定只看被选中的那一条。</p>
     */
    List<CodeGenVerifyRecord> findByCodeGenTaskIdInOrderByVerifyTimeDesc(Collection<Long> codeGenTaskIds);
}
