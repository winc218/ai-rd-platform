package com.bank.aird.service;

import com.bank.aird.enums.MergedStageEnum;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 覆盖率聚合的<b>唯一入口</b>：从 {@code artifact_result.metrics_json} 算三项均值。
 *
 * <h3>为什么必须抽出来（AC-37）</h3>
 * <p>这段聚合原来写在 {@code PipelineService.generateTestReport} 里，只服务于「报告怎么显示」。
 * 而「阶段能不能放行」读的是完全另一套东西（文件级 {@code passed} 布尔），两套读数没有任何
 * 交叉验证。于是出现了最坏的一种组合：报告写「覆盖率未采集」，阶段却 PASS。</p>
 *
 * <p>现在报告与门禁都调本类，<b>同一次聚合、同一份 {@link CoverageSample}</b>，
 * 再交给同一个 {@link CoverageGate#judge} 判。想再造出分叉，得绕开这个类另写一份——
 * 那是看得见的。</p>
 *
 * <h3>只认真实回填的字段</h3>
 * <p>缺失就不计入、绝不补一个「好看的数字」。分母为 0 时返回
 * {@link CoverageSample#notCollected()}，而不是 {@code 0.0}——后者在下游只能被读成
 * 「测了，结果是 0%」。</p>
 */
@Component
public class CoverageAggregator {

    /** 覆盖率取自这两个阶段的执行结果；其余阶段没有覆盖率语义。 */
    private static final MergedStageEnum[] COVERAGE_STAGES = {
            MergedStageEnum.UNIT_TEST_VERIFY, MergedStageEnum.API_CASE_TEST
    };

    private final ArtifactResultService artifactResultService;

    public CoverageAggregator(ArtifactResultService artifactResultService) {
        this.artifactResultService = artifactResultService;
    }

    /**
     * 聚合某需求当前版本故事在 ⑥⑦ 的执行结果。
     *
     * @param requirementId 需求 id
     * @return 三项采样 + 用例总数；无任何执行结果时三项皆未采集
     */
    public CoverageSummary aggregate(Long requirementId) {
        double lineSum = 0;
        double branchSum = 0;
        double apiSum = 0;
        int lineCount = 0;
        int branchCount = 0;
        int apiCount = 0;
        int totalCases = 0;

        for (MergedStageEnum stage : COVERAGE_STAGES) {
            List<java.util.Map<String, Object>> groups = artifactResultService.groupByStory(requirementId, stage);
            for (java.util.Map<String, Object> g : groups) {
                Object filesRaw = g.get("files");
                if (!(filesRaw instanceof List<?> files)) {
                    continue;
                }
                for (Object f : files) {
                    if (!(f instanceof java.util.Map<?, ?> file)) {
                        continue;
                    }
                    if (!(file.get("metrics") instanceof java.util.Map<?, ?> m)) {
                        continue;
                    }
                    if (m.get("caseCount") instanceof Number n) {
                        totalCases += n.intValue();
                    }
                    if (m.get("lineCoverage") instanceof Number n) {
                        lineSum += n.doubleValue();
                        lineCount++;
                    }
                    if (m.get("branchCoverage") instanceof Number n) {
                        branchSum += n.doubleValue();
                        branchCount++;
                    }
                    if (m.get("apiCoverage") instanceof Number n) {
                        apiSum += n.doubleValue();
                        apiCount++;
                    }
                }
            }
        }

        return new CoverageSummary(
                lineCount == 0 ? CoverageSample.notCollected() : CoverageSample.of(lineSum / lineCount),
                branchCount == 0 ? CoverageSample.notCollected() : CoverageSample.of(branchSum / branchCount),
                apiCount == 0 ? CoverageSample.notCollected() : CoverageSample.of(apiSum / apiCount),
                totalCases);
    }
}
