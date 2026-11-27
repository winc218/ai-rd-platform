package com.bank.aird.dto.insights;

/**
 * 一区：需求吞吐（M1–M4，<b>无阶段维度</b>）。
 *
 * <p>PRD §4.4 的硬约束：计划筛选在这一区生效，阶段 / Skill 阶段 / 模型 / 模式四个筛选
 * <b>对本区不生效</b>（它们只影响二区、三区）。所以这四个数在切换"阶段"筛选时<b>不会变</b>——
 * 这是刻意设计，不是 bug；T05 在筛选不适用时置灰就是为这个。</p>
 *
 * @param created       M1 新建数（窗口内）
 * @param completed     M2 完成数（窗口内 TEST_REPORT 的 APPROVE，按需求去重）
 * @param inProgress    M3 在办存量（快照，无环比）
 * @param avgCycleDays  M4 平均交付周期（偏差：幸存者偏差偏短）
 */
public record ThroughputVO(
        CountCardVO created,
        CountCardVO completed,
        CountCardVO inProgress,
        NumberCardVO avgCycleDays) {
}
