package com.bank.aird.repository;

import com.bank.aird.entity.CodeGenFile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 生成产物文件仓储（V42）。
 */
public interface CodeGenFileRepository extends JpaRepository<CodeGenFile, Long> {

    /** 某任务的全部产物（按路径排序，导出与对账都要求顺序稳定）。 */
    List<CodeGenFile> findByTaskIdOrderByFilePathAsc(Long taskId);

    /** 某任务已有的产物条数（重新生成前判断是否要清空）。 */
    long countByTaskId(Long taskId);

    /** 覆盖式重写用：先删该任务的全部旧产物。 */
    void deleteByTaskId(Long taskId);
}
