package com.bank.aird.repository;

import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.MergedStageEnum;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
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

    /**
     * 用量看板 Q-INGEST：一批需求的报告回执标量投影（M9 报告缺失 / 巡检 P2）。
     *
     * <p><b>这条是 T03 补的</b>：设计 §7 的 T02 文件表遗漏了它（表格只列 5 条查询，
     * 而 §3.2 的 M9 明确要读 {@code test_report_ingest}）。补在这里而不是重开 T02，
     * 但留痕——否则下次 review 会以为数据层被随意扩张。</p>
     *
     * <p><b>为什么只取 3 列</b>：M9 只判"有没有行 / 结论是什么 / 归属校验过没有"，
     * 本表还有覆盖率、用例数、失败用例清单等 20 多列，select 实体是白拖全表明细。</p>
     *
     * <p><b>为什么入参是 id 集合而不是时间窗</b>：M9 的候选集合来自需求状态
     * （⑥⑦⑧ 与已完成），与时间无关；巡逻的 P2 更是不带窗口。所以按 id 收口，
     * 一条查询同时服务两处。<b>调用方必须在集合为空时直接返回空列表、不要发这条查询</b>
     * ——{@code in ()} 在部分数据库上是语法错。</p>
     *
     * @param requirementIds 候选需求 ID（非空；调用方保证）
     * @return 这些需求的全部回执行（同一需求可能多次上传，判据按"存在"聚合）
     */
    @Query("select new com.bank.aird.repository.insights.IngestRow("
            + "i.requirementId, i.receiptState, i.ownership) "
            + "from TestReportIngest i "
            + "where i.requirementId in :requirementIds")
    List<com.bank.aird.repository.insights.IngestRow> findInsightsRows(
            @Param("requirementIds") Collection<Long> requirementIds);
}
