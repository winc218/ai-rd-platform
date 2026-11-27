package com.bank.aird.repository.insights;

import com.bank.aird.entity.TestReportIngest;

/**
 * 测试报告回执投影行（Q-INGEST，M9 报告缺失 / 巡检 P2 的唯一取数）。
 *
 * <p><b>为什么这条查询不在 T02 里</b>：设计 §7 的 T02 文件表<b>遗漏</b>了它
 * （表格只列了 5 条查询，而 §3.2 的 M9 明确要读 {@code test_report_ingest}）。
 * 在 T03 补齐而不是重开一次 T02——为一条查询重开一个已交付任务是更贵的做法，
 * 但必须留痕，否则下次 review 会以为数据层被随意扩张。</p>
 *
 * <p><b>为什么只投影 3 列</b>：M9 的判据只需要
 * 「这个需求有没有行」+「行的结论是什么」+「归属校验过没有」。
 * {@code test_report_ingest} 有 20+ 列（覆盖率、用例数、失败用例清单、jacoco 摘要…），
 * select 实体等于把整张明细表拖进堆，而看板只做"缺不缺"的二值判断。</p>
 *
 * <p><b>列顺序 = {@code select new} 参数顺序</b>，与另 6 个投影 record 同一纪律；
 * {@code InsightsProjectionQueryTest} 有逐列语义断言。</p>
 *
 * @param requirementId 需求 ID（按它分组判断"某需求有没有可用报告"）
 * @param receiptState  接收结论：PASS / FAIL / NOT_VERIFIED（<b>不是门禁结论</b>）
 * @param ownership     归属校验结果：VERIFIED / MISMATCH / UNVERIFIABLE
 */
public record IngestRow(
        Long requirementId,
        TestReportIngest.ReceiptState receiptState,
        TestReportIngest.Ownership ownership) {
}
