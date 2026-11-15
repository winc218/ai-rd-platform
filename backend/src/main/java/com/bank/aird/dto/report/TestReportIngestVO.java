package com.bank.aird.dto.report;

import com.bank.aird.entity.TestReportIngest;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * 一次测试报告接收的展示形态。
 *
 * <p><b>为什么把 {@code ownership} 与 {@code receiptState} 都暴露出去</b>：前者回答
 * 「这份报告是不是这个提交产出的」，后者回答「报告本身成立不成立」。两者都成立才谈得上
 * 覆盖率是否达标（那是门禁的事，看报告正文）。把它们合成一个「成功/失败」，用户就无法区分
 * 「传错了提交」和「测试挂了」——而这两件事的下一步动作完全相反。</p>
 */
public record TestReportIngestVO(
        Long id,
        String stage,
        String ownership,
        String receiptState,
        String commitSha,
        String buildInfoCommit,
        Double lineCoverage,
        Double branchCoverage,
        Double apiCoverage,
        Integer caseCount,
        Integer failureCount,
        Integer errorCount,
        Integer skippedCount,
        Double passRate,
        List<String> failedCases,
        String note,
        String jacocoSha256,
        String junitSha256,
        String buildInfoSha256,
        String source,
        String ingestedBy,
        Instant ingestedAt) {

    public static TestReportIngestVO of(TestReportIngest e) {
        return new TestReportIngestVO(
                e.getId(),
                e.getStage() == null ? null : e.getStage().name(),
                e.getOwnership() == null ? null : e.getOwnership().name(),
                e.getReceiptState() == null ? null : e.getReceiptState().name(),
                e.getCommitSha(),
                e.getBuildInfoCommit(),
                e.getLineCoverage(),
                e.getBranchCoverage(),
                e.getApiCoverage(),
                e.getCaseCount(),
                e.getFailureCount(),
                e.getErrorCount(),
                e.getSkippedCount(),
                e.getPassRate(),
                e.getFailedCases() == null || e.getFailedCases().isBlank()
                        ? List.of() : Arrays.asList(e.getFailedCases().split("\\R")),
                e.getNote(),
                e.getJacocoSha256(),
                e.getJunitSha256(),
                e.getBuildInfoSha256(),
                e.getSource(),
                e.getIngestedBy(),
                e.getIngestedAt());
    }
}
