package com.bank.aird.ai;

import com.bank.aird.ai.model.FeatureDraft;
import com.bank.aird.ai.model.ReviewOutput;
import com.bank.aird.ai.model.SpecReviewDraft;
import com.bank.aird.ai.model.StoryDraft;
import com.bank.aird.entity.Requirement;
import com.bank.aird.service.CoverageSample;
import com.bank.aird.entity.SpecDocument;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.service.GenerationContext;
import com.bank.aird.service.MockAiService;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * MOCK 门面实现：把现有 {@link MockAiService} 包进来，<b>行为逐字不变</b>。
 *
 * <p>这里刻意<b>不做</b>任何加工：不重排序、不补默认值、不吞异常。307 基线用例的期望值都建立在
 * {@code MockAiService} 的确定性输出上，门面只要多加一层"顺手美化"就会让基线漂移。</p>
 *
 * <p>{@code specReview} 在 Mock 下没有历史对应物（v1.1 的 ③ 是占位 prompt），这里返回一个
 * 明确的"演示模式"结果，<b>不伪造真实模型的语气</b>。</p>
 */
@Component
public class MockAiGateway implements AiGateway {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(MockAiGateway.class);
    /** Mock 模式统一的模型名（与 {@code MockAiService} 既有口径一致）。 */
    public static final String MOCK_MODEL = "mock-model";

    private final MockAiService mockAiService;
    /** v1.2：Mock 也留痕（否则页面上「AI 执行记录」永远是空的，用户无法对照"这次是不是真跑的"）。 */
    private final AiRunRecorder runRecorder;

    public MockAiGateway(MockAiService mockAiService, AiRunRecorder runRecorder) {
        this.mockAiService = mockAiService;
        this.runRecorder = runRecorder;
    }

    /**
     * Mock 留痕：一次调用写一行，{@code ai_mode=MOCK}、token 两列为 null、{@code skillApplied=false}。
     *
     * <p>为什么不写 {@code skill_id}：Mock 模式<b>不装配 Skill</b>（不读 Skill 表），谎称"执行了 Skill"
     * 会让"哪次用了哪个 Skill"无法对照。</p>
     */
    private AiRunMeta recordMock(AiCallContext ctx, Long requirementId, String rawOutput, long latencyMs) {
        return recordMock(ctx, requirementId, rawOutput, latencyMs, java.util.Map.of());
    }

    /**
     * 同上，但带上这条调用特有的元数据（如 {@code specVersion}）。
     *
     * <p><b>为什么 Mock 也要写这些</b>：读侧（刷新后显示上次预评审）是按版本匹配留痕的，
     * 而 `specVersion` 原先只有 {@code RealAiGateway} 写。默认部署恰恰是 Mock ——
     * 于是"刷新后仍能看到意见"在演示态下完全不生效，读侧永远找不到匹配版本。
     * 这是真机冒烟才发现的：单测喂的是"已经带版本号的留痕"，绕过了写入侧。</p>
     *
     * <p>口径与真实链路对齐：<b>两条链路写同样的元数据</b>，不给 Mock 单开例外。</p>
     */
    private AiRunMeta recordMock(AiCallContext ctx, Long requirementId, String rawOutput, long latencyMs,
                                 java.util.Map<String, Object> extraFields) {
        AiRunMeta meta = AiRunMeta.mock(MOCK_MODEL, latencyMs);
        if (ctx == null || requirementId == null) {
            return meta;
        }
        try {
            // needsHumanConfirm=false 必须<b>显式写</b>，不能靠键缺失表达。
            // Mock 不走解析链，所以「不需要人工核对」这个结论是对的；但以前它是从沉默里
            // 默认出来的（读侧把 null 当 false）。改 fail-closed 之后，键缺失会被判成
            // 「不知道 → 要人工核对」，于是 ④⑧ 的演示流程会全部卡死——下一个人为了跑通
            // 演示就会把读侧改回 fail-open。先把事实写下来，读侧才敢严格。
            java.util.Map<String, Object> fields = new java.util.LinkedHashMap<>();
            fields.put("skillApplied", false);
            fields.put("needsHumanConfirm", false);
            if (extraFields != null) {
                fields.putAll(extraFields);
            }
            Long runId = runRecorder.recordSuccess(ctx, null, meta, rawOutput,
                    AiRunRecorder.STATUS_SUCCESS, fields);
            return new AiRunMeta(runId, AiMode.MOCK, MOCK_MODEL, null, null, latencyMs, null, null, null,
                    meta.startedAt());
        } catch (RuntimeException e) {
            // 留痕失败不能影响业务产出（Mock 是演示路径，宁可少一条记录也不能让页面报错）
            log.warn("Mock 留痕写入异常（不影响产出）：{}", e.getClass().getSimpleName());
            return meta;
        }
    }

    @Override
    public AiMode mode() {
        return AiMode.MOCK;
    }

    @Override
    public AiResult<ReviewOutput> review(AiCallContext ctx, Requirement requirement) {
        long start = System.currentTimeMillis();
        MockAiService.ReviewOutput out = mockAiService.generateReview(requirement);
        // 平移到 ai.model.ReviewOutput（字段名与顺序完全一致，保证语义不漂移）
        ReviewOutput value = new ReviewOutput(out.score(), out.decision(), out.p0Open(), out.p1Open(),
                out.dimensions(), out.p0Issues(), out.p1Issues(), out.reviewOpinion(),
                out.modificationSuggestions(), out.clarificationQuestions());
        return AiResult.of(value, recordMock(ctx, requirement.getId(), com.bank.aird.common.JsonUtil.toJson(value), System.currentTimeMillis() - start));
    }

    /**
     * ② 需规生成。
     *
     * <p><b>必须把打回意见传下去</b>：{@code MockAiService.generateSpecMarkdown(req, ctx)} 在带打回原因时
     * 会插入「本次修订说明」章节（这是 v1.1 已验收的行为）。第一版实现只调了单参重载，
     * 把 ctx 丢了 → Mock 行为漂移 → {@code StageRejectServiceTest.regenerateBumpsSpecVersion...} 变红。
     * 门面包装的唯一职责就是"行为逐字不变"，这里不能图省事。</p>
     */
    @Override
    public AiResult<String> specMarkdown(AiCallContext ctx, Requirement requirement) {
        long start = System.currentTimeMillis();
        String reason = ctx == null ? null : ctx.rejectReason();
        int rejectSeq = ctx == null ? 0 : ctx.round();
        log.info("[mock-gateway] specMarkdown req={} reason={} rejectSeq={}",
                requirement == null ? null : requirement.getId(), reason, rejectSeq);
        GenerationContext genCtx = (reason == null || reason.isBlank()) ? null
                : new GenerationContext(requirement.getId(), MergedStageEnum.SPEC_GENERATE,
                ctx.generationTaskId(), reason, rejectSeq, null, null);
        String md = mockAiService.generateSpecMarkdown(requirement, genCtx);
        return AiResult.of(md, recordMock(ctx, requirement.getId(), md, System.currentTimeMillis() - start));
    }

    @Override
    public AiResult<SpecReviewDraft> specReview(AiCallContext ctx, Requirement requirement,
                                                 SpecDocument spec) {
        long start = System.currentTimeMillis();
        // Mock 下明确给出"演示模式"结论，不模拟真实模型的评分
        SpecReviewDraft draft = new SpecReviewDraft(
                null, "人工拍板",
                List.of("演示模式：未调用真实模型，不产出预评审问题清单"),
                List.of("切换到真实 AI 后，此处显示模型给出的预评审意见"),
                "演示模式（Mock）下的需规预评审占位结果；最终结论由人工拍板。");
        // 带上 specVersion：读侧靠它判断这条意见评的是哪一版。拿不到就**不写这个键**
        // ——写 0 会让读侧把它当成 v0 去匹配，那比没有更糟。
        java.util.Map<String, Object> extra = (spec == null || spec.getVersion() == null)
                ? java.util.Map.of()
                : java.util.Map.of("specVersion", spec.getVersion());
        return AiResult.of(draft, recordMock(ctx, requirement.getId(),
                com.bank.aird.common.JsonUtil.toJson(draft), System.currentTimeMillis() - start, extra));
    }

    @Override
    public AiResult<List<FeatureDraft>> featureStories(AiCallContext ctx, Requirement requirement) {
        long start = System.currentTimeMillis();
        List<MockAiService.FeatureDraft> drafts = mockAiService.generateFeaturesAndStories(requirement);
        List<FeatureDraft> value = drafts.stream()
                .map(fd -> new FeatureDraft(fd.name(), fd.description(),
                        fd.stories().stream()
                                .map(sd -> new StoryDraft(sd.title(), sd.description(), sd.acs(),
                                        sd.storyPoint(), sd.taskTemplateId(), sd.priority()))
                                .toList()))
                .toList();
        return AiResult.of(value, recordMock(ctx, requirement.getId(), com.bank.aird.common.JsonUtil.toJson(value), System.currentTimeMillis() - start));
    }

    @Override
    public AiResult<List<Map<String, Object>>> fileResults(AiCallContext ctx, Requirement requirement,
                                                            UserStory story, MergedStageEnum stage,
                                                            int round, boolean forceBlockFile) {
        long start = System.currentTimeMillis();
        List<Map<String, Object>> files =
                mockAiService.generateFileResults(requirement, story, stage, round, forceBlockFile);
        return AiResult.of(files, recordMock(ctx, requirement.getId(), com.bank.aird.common.JsonUtil.toJson(files), System.currentTimeMillis() - start));
    }

    @Override
    public AiResult<String> testReport(AiCallContext ctx, Requirement requirement,
                                       int totalStories, int totalCases,
                                       CoverageSample avgLine, CoverageSample avgBranch,
                                       CoverageSample apiCoverage) {
        long start = System.currentTimeMillis();
        String md = mockAiService.generateTestReport(requirement, totalStories, totalCases,
                avgLine, avgBranch, apiCoverage);
        return AiResult.of(md, recordMock(ctx, requirement.getId(), md, System.currentTimeMillis() - start));
    }
}
