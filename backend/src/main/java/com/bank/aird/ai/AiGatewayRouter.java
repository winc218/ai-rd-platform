package com.bank.aird.ai;

import com.bank.aird.ai.model.FeatureDraft;
import com.bank.aird.ai.model.ReviewOutput;
import com.bank.aird.ai.model.SpecReviewDraft;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SpecDocument;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.service.CoverageSample;
import com.bank.aird.service.CoverageSummary;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 网关路由器（{@code @Primary}）：<b>每次调用</b>读 {@link AiModeService#current()}，
 * 再按<b>阶段</b>决定转发给 {@link RealAiGateway} 还是 {@link MockAiGateway}。
 *
 * <p><b>为什么用运行时路由而不是 {@code @ConditionalOnProperty}</b>（方案 §2.1 / D2）：</p>
 * <ol>
 *   <li>{@code @ConditionalOnProperty} 在启动时求值——管理员在页面停用/启用模型配置后必须重启才生效，
 *       而本仓库的模型配置本来就是运行时增删改的，重启语义与之矛盾；</li>
 *   <li>路由是单 Bean，注入点只有一个，{@code @Transactional} 测试上下文不会出现"两个候选 Bean"；</li>
 *   <li>同一进程内可以对同一输入各跑一次 Mock 与真实，这是验收判据「产物与 Mock 明显不同」的前提。</li>
 * </ol>
 *
 * <p><b>为什么还要按阶段路由（v1.2 终验 D5 修复）</b>：只看全局 {@code aiMode} 时，
 * REAL 模式会让<b>全部</b> 11 个阶段都走真实网关，而其中 ⑥⑦ 的真实产物尚无落仓库的路径、
 * 会 fail-closed 抛异常；同时徽标又按 {@link AiStagePolicy#REAL_STAGES} 少报，
 * 造成"说的和做的不一致"。按阶段路由后，路由与徽标共用 {@link AiStagePolicy} 同一份名单，
 * 页面上标的即是代码里真正执行的。</p>
 *
 * <p><b>失败语义</b>：真实模式的异常<b>原样上抛</b>，这里不做任何 catch——一旦吞掉并在路由层降级成
 * Mock，就等于让"真实生效"的所有判据失效（D5）。</p>
 */
@Component
@Primary
public class AiGatewayRouter implements AiGateway {

    private final MockAiGateway mockAiGateway;
    private final RealAiGateway realAiGateway;
    private final AiModeService aiModeService;

    public AiGatewayRouter(MockAiGateway mockAiGateway, RealAiGateway realAiGateway,
                           AiModeService aiModeService) {
        this.mockAiGateway = mockAiGateway;
        this.realAiGateway = realAiGateway;
        this.aiModeService = aiModeService;
    }

    /** 本路由器当前会转发给哪个实现（即列表/状态页展示的 {@code aiMode}）。 */
    @Override
    public AiMode mode() {
        return aiModeService.current();
    }

    /** 当前<b>全局</b>生效的实现（不看阶段）。仅供不区分阶段的调用方与测试使用。 */
    AiGateway delegate() {
        return aiModeService.current() == AiMode.REAL ? realAiGateway : mockAiGateway;
    }

    /**
     * 按阶段选择实现：<b>徽标与路由共用 {@link AiStagePolicy} 这一份名单</b>。
     *
     * @param stage 阶段；{@code null} 保守走 Mock
     */
    AiGateway delegate(SkillStageEnum stage) {
        boolean real = AiStagePolicy.usesReal(aiModeService.current(), stage,
                aiModeService.isForceMock());
        return real ? realAiGateway : mockAiGateway;
    }

    /** 清理缓存：本方法存在只为让 {@code delegate(stage)} 与 {@code mode()} 语义对齐，无副作用。 */
    @Override
    public AiResult<ReviewOutput> review(AiCallContext ctx, Requirement requirement) {
        return delegate(com.bank.aird.enums.SkillStageEnum.REQUIREMENT_REVIEW).review(ctx, requirement);
    }

    @Override
    public AiResult<String> specMarkdown(AiCallContext ctx, Requirement requirement) {
        return delegate(SkillStageEnum.SPEC_GENERATE).specMarkdown(ctx, requirement);
    }

    @Override
    public AiResult<SpecReviewDraft> specReview(AiCallContext ctx, Requirement requirement,
                                                 SpecDocument spec) {
        return delegate(SkillStageEnum.SPEC_REVIEW).specReview(ctx, requirement, spec);
    }

    @Override
    public AiResult<List<FeatureDraft>> featureStories(AiCallContext ctx, Requirement requirement) {
        return delegate(SkillStageEnum.FEATURE_STORY_GENERATE).featureStories(ctx, requirement);
    }

    @Override
    public AiResult<List<Map<String, Object>>> fileResults(AiCallContext ctx, Requirement requirement,
                                                            UserStory story, MergedStageEnum stage,
                                                            int round, boolean forceBlockFile) {
        // ⑤⑥⑦ 各自对应「生成」阶段的 SkillStageEnum。⑤ 已在 REAL_STAGES 内 → 真实模式下走真实网关；
        // ⑥⑦ 不在名单内 → 仍走 Mock（原因见 AiStagePolicy#REAL_STAGES 的 javadoc）。
        SkillStageEnum skillStage = switch (stage) {
            case CODE_GEN_REVIEW -> SkillStageEnum.CODE_GENERATE;
            case UNIT_TEST_VERIFY -> SkillStageEnum.UNIT_TEST_GENERATE;
            case API_CASE_TEST -> SkillStageEnum.API_CASE_GENERATE;
            default -> null;
        };
        return delegate(skillStage).fileResults(ctx, requirement, story, stage, round, forceBlockFile);
    }

    @Override
    public AiResult<List<Map<String, Object>>> planFiles(AiCallContext ctx, Requirement requirement,
                                                         UserStory story) {
        // 计划复用「生成」阶段的 SkillStageEnum：它已经在 REAL_STAGES 名单内，
        // 因此真实模式下真的走真实模型、演示模式下走 Mock，不需要新增阶段枚举。
        // 「只出计划、不出内容」由 ctx.planOnly() 驱动 PromptAssembler 追加 PLAN 块来实现——
        // 也就是说：**换的是调用形态，不是阶段**。
        return delegate(SkillStageEnum.CODE_GENERATE).planFiles(ctx, requirement, story);
    }

    @Override
    public AiResult<String> testReport(AiCallContext ctx, Requirement requirement,
                                       int totalStories, CoverageSummary coverage) {
        return delegate(SkillStageEnum.TEST_REPORT).testReport(ctx, requirement, totalStories, coverage);
    }
}
