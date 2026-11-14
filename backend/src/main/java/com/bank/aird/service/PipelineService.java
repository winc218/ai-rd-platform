package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.report.TestReportVO;
import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageBlockRecord;
import com.bank.aird.entity.TestReport;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageBlockRecordRepository;
import com.bank.aird.repository.TestReportRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * 流水线推进服务：AI 自动阶段的编排（②需规生成、④特性故事生成、⑤⑥⑦ 自闭环、⑧报告生成）。
 *
 * <p><b>④ 版本化</b>：{@link #generateFeaturesAndStories} 不再物理删除旧产物，而是委派
 * {@link FeatureVersionService} 做「旧版 active=false + 新版 version+1」（系统设计 §2.4 方案 A）。</p>
 *
 * <p><b>⑧ 打回语义（P1-1）</b>：打回不再「原地重写报告」，而是退回 ⑤ 重跑
 * （{@link #runAutoLoopChain(Requirement, List, List, GenerationContext)}），重跑后自然出新的汇总报告。</p>
 */
@Service
public class PipelineService {

    private final StateMachineService stateMachine;
    private final ReviewService reviewService;
    private final SpecDocService specDocService;
    private final FeatureVersionService featureVersionService;
    private final MockAiService mockAiService;
    private final AutoLoopOrchestrator autoLoopOrchestrator;
    private final ArtifactResultService artifactResultService;
    private final RequirementRepository requirementRepository;
    private final UserStoryRepository userStoryRepository;
    private final StageBlockRecordRepository blockRecordRepository;
    private final TestReportRepository testReportRepository;
    private final GenerationTaskRepository generationTaskRepository;
    /** v1.2：AI 门面（按模式路由到 Mock 或真实 Skill 执行）。 */
    private final com.bank.aird.ai.AiGateway aiGateway;
    /** v1.2：产物签名组装。 */
    private final com.bank.aird.ai.AiArtifactSignature aiArtifactSignature;
    private final IdGenerator idGenerator;

    public PipelineService(StateMachineService stateMachine, ReviewService reviewService,
                           SpecDocService specDocService, FeatureVersionService featureVersionService,
                           MockAiService mockAiService, AutoLoopOrchestrator autoLoopOrchestrator,
                           ArtifactResultService artifactResultService,
                           RequirementRepository requirementRepository,
                           UserStoryRepository userStoryRepository,
                           StageBlockRecordRepository blockRecordRepository,
                           TestReportRepository testReportRepository,
                           GenerationTaskRepository generationTaskRepository,
                           com.bank.aird.ai.AiGateway aiGateway,
                           com.bank.aird.ai.AiArtifactSignature aiArtifactSignature,
                           IdGenerator idGenerator) {
        this.stateMachine = stateMachine;
        this.reviewService = reviewService;
        this.specDocService = specDocService;
        this.featureVersionService = featureVersionService;
        this.mockAiService = mockAiService;
        this.autoLoopOrchestrator = autoLoopOrchestrator;
        this.artifactResultService = artifactResultService;
        this.requirementRepository = requirementRepository;
        this.userStoryRepository = userStoryRepository;
        this.blockRecordRepository = blockRecordRepository;
        this.testReportRepository = testReportRepository;
        this.generationTaskRepository = generationTaskRepository;
        this.aiGateway = aiGateway;
        this.aiArtifactSignature = aiArtifactSignature;
        this.idGenerator = idGenerator;
    }

    /** 上传后触发 AI 可行性评审（进入 ① 卡点待确认）。 */
    @Transactional
    public void runInitialReview(Requirement requirement) {
        reviewService.runAiReview(requirement);
        requirement.setUpdatedAt(Instant.now());
        requirementRepository.save(requirement);
    }

    /** ① 确认后：自动执行 ② 需规生成 → 进入 ③ 需规待评审。 */
    @Transactional
    public void afterReqReviewConfirmed(Requirement requirement) {
        stateMachine.transition(requirement, RequirementStatus.SPEC_GENERATING, null, "AI", "AUTO_ADVANCE", "需规生成开始");
        specDocService.generate(requirement);
        stateMachine.transition(requirement, RequirementStatus.SPEC_PENDING_REVIEW, null, "AI", "SPEC_GENERATED", "AI 生成需求规格说明书成功");
    }

    /** ③ 确认后：自动执行 ④ 特性故事生成 → 进入特性故事待确认。 */
    @Transactional
    public void afterSpecReviewConfirmed(Requirement requirement) {
        stateMachine.transition(requirement, RequirementStatus.FEATURE_STORY_GENERATING, null, "AI", "AUTO_ADVANCE", "特性故事生成开始");
        generateFeaturesAndStories(requirement);
        stateMachine.transition(requirement, RequirementStatus.FEATURE_STORY_PENDING_CONFIRM, null, "AI", "FEATURE_STORY_GENERATED", "AI 生成特性与用户故事清单成功");
    }

    /** 首次/常规生成（无打回上下文）：仍走版本化，避免物理删除。 */
    @Transactional
    public void generateFeaturesAndStories(Requirement requirement) {
        generateFeaturesAndStories(requirement, null);
    }

    /** ④（重新）生成：版本化落库（旧版 active=false 保留，新版 version+1）。 */
    @Transactional
    public void generateFeaturesAndStories(Requirement requirement, GenerationContext ctx) {
        featureVersionService.regenerate(requirement, ctx);
    }

    /**
     * ④ 确认后：自动执行 ⑤⑥⑦ 自闭环 → ⑧ 报告生成 → 测试报告待确认。
     * 任一阶段阻断则停留在 BLOCKED，等待人工处置。
     */
    @Transactional
    public void afterFeatureStoryConfirmed(Requirement requirement) {
        runAutoLoopChain(requirement, null);
    }

    /** 自闭环链（全量）：从当前状态起点依次执行 ⑤→⑥→⑦→⑧。 */
    @Transactional
    public void runAutoLoopChain(Requirement requirement, List<Long> blockedStoryIds) {
        runAutoLoopChain(requirement, blockedStoryIds, null, (GenerationContext) null);
    }

    /**
     * 自闭环链（指定故事 + 生成上下文）：⑧ 打回 / ⑫⑬ 退回后重跑使用。
     *
     * @param blockedStoryIds 演示/测试用强制阻断故事集（通常 null）
     * @param onlyStoryIds    只返工这些故事（null/空 = 全量）；其余故事的文件级结果保持不变
     * @param ctx             生成上下文（携带打回原因与 taskId，用于报告 generation_task_id 与说明）
     */
    @Transactional
    public void runAutoLoopChain(Requirement requirement, List<Long> blockedStoryIds,
                                 List<Long> onlyStoryIds, GenerationContext ctx) {
        MergedStageEnum[] loopStages = {MergedStageEnum.CODE_GEN_REVIEW,
                MergedStageEnum.UNIT_TEST_VERIFY, MergedStageEnum.API_CASE_TEST};
        RequirementStatus[] inProgress = {RequirementStatus.CODE_GEN_REVIEWING,
                RequirementStatus.UNIT_TEST_VERIFYING, RequirementStatus.API_CASE_TESTING};
        RequirementStatus[] next = {RequirementStatus.UNIT_TEST_VERIFYING,
                RequirementStatus.API_CASE_TESTING, RequirementStatus.REPORT_GENERATING};

        // 确定起点：当前状态若是某个合并阶段的 in-progress，从该阶段开始；否则从 ⑤ 开始
        int start = 0;
        for (int i = 0; i < inProgress.length; i++) {
            if (requirement.getStatus() == inProgress[i]) {
                start = i;
                break;
            }
        }
        if (requirement.getStatus() == RequirementStatus.FEATURE_STORY_CONFIRMED) {
            stateMachine.transition(requirement, RequirementStatus.CODE_GEN_REVIEWING, null, "AI", "AUTO_ADVANCE", "代码生成+评审自闭环开始");
        }
        for (int i = start; i < loopStages.length; i++) {
            if (requirement.getStatus() != inProgress[i]) {
                stateMachine.transition(requirement, inProgress[i], null, "AI", "AUTO_ADVANCE",
                        loopStages[i].getLabel() + "自闭环开始");
            }
            AutoLoopOrchestrator.LoopResult result =
                    autoLoopOrchestrator.run(requirement, loopStages[i], blockedStoryIds, onlyStoryIds);
            if (result.outcome() == AutoLoopOrchestrator.Outcome.BLOCK) {
                stateMachine.transition(requirement, RequirementStatus.BLOCKED, null, "AI",
                        "AUTOLOOP_BLOCKED", result.reason());
                return;
            }
            stateMachine.transition(requirement, next[i], null, "AI", "AUTOLOOP_PASS",
                    loopStages[i].getLabel() + "自闭环通过（第 " + (result.rounds() + 1) + " 轮）");
        }
        // ⑦ 通过 → ⑧ 测试报告生成
        generateTestReport(requirement, ctx);
        stateMachine.transition(requirement, RequirementStatus.REPORT_PENDING_CONFIRM, null, "AI", "TEST_REPORT_GENERATED", "AI 生成测试报告成功");
    }

    /** 兼容重载：仅携带原因字符串（无 taskId，不写 generation_task_id）。 */
    @Transactional
    public void runAutoLoopChain(Requirement requirement, List<Long> blockedStoryIds,
                                 List<Long> onlyStoryIds, String reason) {
        GenerationContext ctx = reason == null ? null
                : new GenerationContext(requirement.getId(), MergedStageEnum.TEST_REPORT, null, reason, 0, null, onlyStoryIds);
        runAutoLoopChain(requirement, blockedStoryIds, onlyStoryIds, ctx);
    }

    /** ⑧ 测试报告（重新）生成：Markdown 落 test_report 表（版本递增，在线查看优先）。 */
    @Transactional
    public void generateTestReport(Requirement requirement) {
        generateTestReport(requirement, null);
    }

    /** ⑧ 测试报告（重新）生成：版本 +1，并回写 generation_task_id（可追溯到哪次打回/重跑）。 */
    @Transactional
    public void generateTestReport(Requirement requirement, GenerationContext ctx) {
        List<UserStory> stories = userStoryRepository.findByRequirementId(requirement.getId());
        int totalCases = 0;
        // 覆盖率从真实执行结果聚合（v1.2：替换原来写死的 93.5 / 100.0 / 100.0）
        double lineSum = 0;
        double branchSum = 0;
        double apiSum = 0;
        int lineCount = 0;
        int branchCount = 0;
        int apiCount = 0;
        for (MergedStageEnum stage : new MergedStageEnum[]{MergedStageEnum.UNIT_TEST_VERIFY, MergedStageEnum.API_CASE_TEST}) {
            var groups = artifactResultService.groupByStory(requirement.getId(), stage);
            for (var g : groups) {
                @SuppressWarnings("unchecked")
                List<java.util.Map<String, Object>> files = (List<java.util.Map<String, Object>>) g.get("files");
                for (var f : files) {
                    Object metrics = f.get("metrics");
                    if (metrics instanceof java.util.Map<?, ?> m) {
                        if (m.get("caseCount") instanceof Number n) {
                            totalCases += n.intValue();
                        }
                        // 只认执行器真实回填的覆盖率字段；缺失就不计入，绝不补一个"好看的数字"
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
        }
        // 三态：采样到就带数值，没采到是「未采集」而不是 0。
        // 这里不能落 0.0——0.0 在下游只能被读成「测了，结果是 0%」，
        // 而本方法的语义是「聚合执行结果」，没采到就是不知道。
        CoverageSample avgLine = lineCount == 0
                ? CoverageSample.notCollected() : CoverageSample.of(lineSum / lineCount);
        CoverageSample avgBranch = branchCount == 0
                ? CoverageSample.notCollected() : CoverageSample.of(branchSum / branchCount);
        CoverageSample apiCoverage = apiCount == 0
                ? CoverageSample.notCollected() : CoverageSample.of(apiSum / apiCount);

        com.bank.aird.ai.AiCallContext aiCtx = com.bank.aird.ai.AiCallContext.of(
                com.bank.aird.enums.SkillStageEnum.TEST_REPORT, MergedStageEnum.TEST_REPORT,
                requirement.getId());
        com.bank.aird.ai.AiResult<String> result = aiGateway.testReport(aiCtx, requirement, stories.size(),
                totalCases, avgLine, avgBranch, apiCoverage);
        String report = result.value();
        int nextVersion = testReportRepository.findTopByRequirementIdOrderByVersionDesc(requirement.getId())
                .map(r -> r.getVersion() + 1).orElse(1);
        TestReport tr = new TestReport();
        tr.setId(idGenerator.nextId());
        tr.setRequirementId(requirement.getId());
        tr.setContentMarkdown(report);
        tr.setVersion(nextVersion);
        tr.setGenerationTaskId(ctx == null ? null : ctx.generationTaskId());
        tr.setCreatedAt(Instant.now());
        // v1.2：记录本条产物的真实来源（MOCK / REAL）与对应留痕
        tr.setAiMode(result.meta() == null || result.meta().mode() == null
                ? "MOCK" : result.meta().mode().name());
        tr.setSkillRunId(result.meta() == null ? null : result.meta().runId());
        testReportRepository.save(tr);
        requirement.setUpdatedAt(Instant.now());
        requirementRepository.save(requirement);
    }

    public String getTestReport(Long requirementId) {
        return testReportRepository.findTopByRequirementIdOrderByVersionDesc(requirementId)
                .map(TestReport::getContentMarkdown)
                .orElseThrow(() -> BusinessException.notFound("该需求暂未生成测试报告"));
    }

    /**
     * ⑧ 测试报告详情（P1#8）：在原有 markdown 之上补齐 {@code version / generatedAt / generationTaskId /
     * revisionNote}，供前端显示「生成时间」与版本横幅。
     *
     * <p>{@code generatedAt} 取报告落库的 {@code createdAt}，<b>不使用当前时间兜底</b>：
     * 刷新页面时间不变，重跑后自然更新为新版本的落库时刻。</p>
     */
    public TestReportVO testReportDetail(Long requirementId) {
        TestReport report = testReportRepository.findTopByRequirementIdOrderByVersionDesc(requirementId)
                .orElseThrow(() -> BusinessException.notFound("该需求暂未生成测试报告"));
        String revisionNote = report.getGenerationTaskId() == null ? null
                : generationTaskRepository.findById(report.getGenerationTaskId())
                .map(GenerationTask::getRevisionNote)
                .orElse(null);
        return new TestReportVO(report.getId(), report.getRequirementId(), report.getVersion(),
                report.getCreatedAt(), report.getGenerationTaskId(), revisionNote,
                report.getContentMarkdown(),
                report.getAiMode() == null ? "MOCK" : report.getAiMode(),
                aiArtifactSignature.of(report.getAiMode(), report.getSkillRunId(), report.getCreatedAt()));
    }

    /** 最新测试报告版本号（⑧ 打回重跑完成后回写 generation_task.version_to）。 */
    public int latestTestReportVersion(Long requirementId) {
        return testReportRepository.findTopByRequirementIdOrderByVersionDesc(requirementId)
                .map(TestReport::getVersion)
                .orElseThrow(() -> BusinessException.notFound("该需求暂未生成测试报告"));
    }

    /** 当前阻断阶段（取最近一条未处置阻断记录）。 */
    public StageBlockRecord currentBlock(Long requirementId) {
        return blockRecordRepository
                .findTopByRequirementIdAndActionIsNullOrderByCreatedAtDesc(requirementId).orElse(null);
    }
}
