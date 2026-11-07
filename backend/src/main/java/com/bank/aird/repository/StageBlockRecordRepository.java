package com.bank.aird.repository;

import com.bank.aird.entity.StageBlockRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface StageBlockRecordRepository extends JpaRepository<StageBlockRecord, Long> {
    List<StageBlockRecord> findByRequirementIdOrderByCreatedAtDesc(Long requirementId);
    Optional<StageBlockRecord> findTopByRequirementIdAndActionIsNullOrderByCreatedAtDesc(Long requirementId);

    /**
     * 全部「未处置」阻断记录（处方 4：待办一次查回后每需求取最新一条，替代逐需求查询）。
     *
     * <p>「未处置阻断」应恒为个位数，全量拉取后在内存里按需求取第一条即可。</p>
     */
    List<StageBlockRecord> findByActionIsNullOrderByCreatedAtDesc();
}
