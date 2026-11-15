package com.bank.aird.ai;

import com.bank.aird.ai.model.FeatureDraft;
import com.bank.aird.ai.model.ReviewOutput;
import com.bank.aird.ai.model.SpecReviewDraft;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SpecDocument;
import com.bank.aird.service.CoverageSample;
import com.bank.aird.service.CoverageSummary;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.MergedStageEnum;

import java.util.List;
import java.util.Map;

/**
 * AI 门面：业务层唯一依赖（5 个业务调用方 + ③ 预评审）。
 *
 * <p><b>为什么是门面 + 路由两层</b>（方案 §2.1）：</p>
 * <ol>
 *   <li>业务层只认这一个接口，"生成 + 手工解析"收进一次调用，调用方不再各自拼 prompt/解析；</li>
 *   <li>MOCK / REAL 的实现由 {@link AiGatewayRouter} 在<b>运行时</b>按 {@link AiModeService}
 *       的裁决结果转发 —— 管理员停用配置即时生效，不需要重启（这是不用
 *       {@code @ConditionalOnProperty} 的原因）；</li>
 *   <li>同一进程内可以对同一输入各跑一次 Mock 与真实，这是验收判据「产物与 Mock 明显不同」的前提。</li>
 * </ol>
 *
 * <p>方法返回值统一包 {@link AiResult}：产物 + 留痕元数据（模式/模型/耗时/token）+ 解析可信度。</p>
 */
public interface AiGateway {

    /** 本次调用实际生效的模式（路由器的选择结果）。 */
    AiMode mode();

    /** ① 需求可行性评审。 */
    AiResult<ReviewOutput> review(AiCallContext ctx, Requirement requirement);

    /** ② 需求规格说明书生成（Markdown）。 */
    AiResult<String> specMarkdown(AiCallContext ctx, Requirement requirement);

    /** ③ 需规预评审意见（人工仍拍板）。 */
    AiResult<SpecReviewDraft> specReview(AiCallContext ctx, Requirement requirement, SpecDocument spec);

    /** ④ 特性与用户故事生成。 */
    AiResult<List<FeatureDraft>> featureStories(AiCallContext ctx, Requirement requirement);

    /** ⑤⑥⑦ 文件级结果（自闭环，按轮次递进）。 */
    AiResult<List<Map<String, Object>>> fileResults(AiCallContext ctx, Requirement requirement,
                                                    UserStory story, MergedStageEnum stage,
                                                    int round, boolean forceBlockFile);

    /**
     * ⑪ 测试报告生成。
     *
     * <p>覆盖率用 {@link CoverageSample} 传：<b>「没采集到」与「测了是 0」必须在类型上分开</b>。
     * 原来传 {@code double} 并以 {@code 0.0} 表示「没有执行结果」，下游无从区分，
     * 页面只能把「没测」显示成「实测 0%」。</p>
     *
     * <p><b>v3.1 起改传整个 {@link CoverageSummary}</b>：报告需要的不再只是三项覆盖率——
     * 外部 surefire 报告还带来用例通过率与失败数（原来平台连「有没有用例失败」都不知道）。
     * 若继续按参数逐个加，每加一个指标都要改 7 个文件；收成一个聚合值，增加指标时改动面
     * 只落在 {@code CoverageAggregator} 与渲染器两处。</p>
     */
    AiResult<String> testReport(AiCallContext ctx, Requirement requirement,
                                int totalStories, CoverageSummary coverage);
}
