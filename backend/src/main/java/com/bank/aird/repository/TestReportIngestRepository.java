package com.bank.aird.repository;

import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.MergedStageEnum;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TestReportIngestRepository extends JpaRepository<TestReportIngest, Long> {

    /** 接收流水（新的在前）：界面上要看「最近收了几次、哪次没对上都记着」。 */
    List<TestReportIngest> findByRequirementIdOrderByIngestedAtDescIdDesc(Long requirementId);

    /**
     * 某阶段最新一次接收（<b>含失败行</b>）。
     *
     * <p>刻意不过滤 {@code receiptState}：最新一次如果归属不符，该阶段就应当显示
     * 「未采集（最新报告归属不符）」，而不是回落到更早的、已过时的成功报告——
     * 那等于「这次的证据不对，那就用上次的」，正是本项目反复禁止的那种兜底。</p>
     */
    Optional<TestReportIngest> findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(
            Long requirementId, MergedStageEnum stage);
}
