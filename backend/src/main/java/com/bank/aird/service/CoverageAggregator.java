package com.bank.aird.service;

import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.TestReportIngestRepository;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 覆盖率聚合的<b>唯一入口</b>：把「外部报告」与「阶段产物指标」合成一份
 * {@link CoverageSummary}，供 ⑧ 报告显示与 ⑥⑦ 放行判定共同读取。
 *
 * <h3>为什么必须抽出来（AC-37）</h3>
 * <p>这段聚合原来写在 {@code PipelineService.generateTestReport} 里，只服务于「报告怎么显示」。
 * 而「阶段能不能放行」读的是完全另一套东西（文件级 {@code passed} 布尔），两套读数没有任何
 * 交叉验证。于是出现了最坏的一种组合：报告写「覆盖率未采集」，阶段却 PASS。</p>
 *
 * <h3>取数优先级（v3.1 报告接收）</h3>
 * <pre>
 * 该阶段最新一条 test_report_ingest
 *   ├─ 存在且 ownership=VERIFIED → 用它的数（外部报告是 v3.1 口径下的唯一权威来源）
 *   ├─ 存在但不是 VERIFIED      → 该阶段三项皆「未采集」
 *   └─ 不存在                   → 回落到 artifact_result.metrics_json（Mock / 历史数据）
 * </pre>
 * <p><b>「存在但不成立」时不回落</b>是刻意的：那等于「这份报告对不上提交，那我们还是用编的数吧」。
 * 最新证据不可信时，正确的结论是「不知道」，不是「用旧的」。</p>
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
    private final TestReportIngestRepository ingestRepository;

    public CoverageAggregator(ArtifactResultService artifactResultService,
                              TestReportIngestRepository ingestRepository) {
        this.artifactResultService = artifactResultService;
        this.ingestRepository = ingestRepository;
    }

    /**
     * 聚合某需求的 ⑥⑦ 执行结果。
     *
     * @param requirementId 需求 id
     * @return 三项采样 + 用例统计；无任何执行结果时全部未采集
     */
    public CoverageSummary aggregate(Long requirementId) {
        StageNumbers unit = numbersFor(requirementId, MergedStageEnum.UNIT_TEST_VERIFY);
        StageNumbers api = numbersFor(requirementId, MergedStageEnum.API_CASE_TEST);

        int totalCases = nz(unit.caseCount()) + nz(api.caseCount());

        // 通过率只在「至少有阶段用了外部报告」时才可能有值：Mock 的 passRate 是编的，
        // 拿它算出来的通过率会让报告显示一个没有人测过的数。
        CoverageSample passRate = CoverageSample.notCollected();
        int failedCases = 0;
        if (unit.fromReport() || api.fromReport()) {
            int executed = unit.executed() + api.executed();
            int failed = nz(unit.failed()) + nz(api.failed());
            failedCases = failed;
            if (executed > 0) {
                int passed = Math.max(0, executed - failed);
                double raw = passed * 100.0 / executed;
                passRate = CoverageSample.of(Math.round(raw * 100.0) / 100.0);
            }
        }

        return new CoverageSummary(unit.line(), unit.branch(), api.api(), totalCases, passRate, failedCases,
                // ⑥⑦ 任一阶段用了「自证」报告，这批数字就整体没有外部锚点——
                // 报告是一张表给一个人看的，不能一半标来源一半不标。
                unit.selfDeclared() || api.selfDeclared());
    }

    /** 某阶段的取数：外部报告优先，否则回落到阶段产物指标。 */
    private StageNumbers numbersFor(Long requirementId, MergedStageEnum stage) {
        TestReportIngest latest = ingestRepository
                .findFirstByRequirementIdAndStageOrderByIngestedAtDescIdDesc(requirementId, stage)
                .orElse(null);
        if (latest != null) {
            if (latest.getOwnership() == TestReportIngest.Ownership.VERIFIED) {
                return StageNumbers.ofReport(latest);
            }
            // 最新一份报告不成立：不许回落到旧指标（见类注释）
            return StageNumbers.none();
        }
        return fromArtifacts(requirementId, stage);
    }

    /** 从 {@code artifact_result.metrics_json} 取数（Mock / 报告接收链路之前的存量数据）。 */
    private StageNumbers fromArtifacts(Long requirementId, MergedStageEnum stage) {
        double lineSum = 0;
        double branchSum = 0;
        double apiSum = 0;
        int lineCount = 0;
        int branchCount = 0;
        int apiCount = 0;
        int cases = 0;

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
                    cases += n.intValue();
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

        return new StageNumbers(
                lineCount == 0 ? CoverageSample.notCollected() : CoverageSample.of(lineSum / lineCount),
                branchCount == 0 ? CoverageSample.notCollected() : CoverageSample.of(branchSum / branchCount),
                apiCount == 0 ? CoverageSample.notCollected() : CoverageSample.of(apiSum / apiCount),
                cases, 0, 0, false,
                // 阶段产物指标是平台自己算出来的，不存在「自证」问题
                false);
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    /**
     * 单阶段的取数结果。
     *
     * @param fromReport    数据是否来自外部报告——决定「通过率」能不能被算（Mock 的通过率是编的）
     * @param caseCount     用例数（可能未知）
     * @param skipped       跳过数（只有外部报告知道）
     * @param failed        失败数 failures+errors（只有外部报告知道）
     * @param selfDeclared  这份报告是否属「自证」（平台无提交记录，按上传人声明的 commit 记账）
     */
    private record StageNumbers(CoverageSample line, CoverageSample branch, CoverageSample api,
                                Integer caseCount, Integer skipped, Integer failed, boolean fromReport,
                                boolean selfDeclared) {

        static StageNumbers none() {
            return new StageNumbers(CoverageSample.notCollected(), CoverageSample.notCollected(),
                    CoverageSample.notCollected(), null, null, null, true, false);
        }

        static StageNumbers ofReport(TestReportIngest r) {
            return new StageNumbers(sample(r.getLineCoverage()), sample(r.getBranchCoverage()),
                    sample(r.getApiCoverage()), r.getCaseCount(), r.getSkippedCount(),
                    r.getFailureCount() == null && r.getErrorCount() == null
                            ? null
                            : nz(r.getFailureCount()) + nz(r.getErrorCount()),
                    true,
                    // 存量行 basis 为空 = 来源未知，按「非自证」处理：不能把不知道来源的
                    // 历史数据一律说成自证，那会让来源标签失去信息量。
                    r.getOwnershipBasis() == TestReportIngest.Basis.SELF_DECLARED);
        }

        private static int nz(Integer v) {
            return v == null ? 0 : v;
        }

        /** 真正执行过的用例数：报告里没有用例信息时为 0（= 不参与通过率计算）。 */
        int executed() {
            if (caseCount == null) {
                return 0;
            }
            return Math.max(0, caseCount - nz(skipped));
        }

        private static CoverageSample sample(Double v) {
            return v == null ? CoverageSample.notCollected() : CoverageSample.of(v);
        }
    }
}
