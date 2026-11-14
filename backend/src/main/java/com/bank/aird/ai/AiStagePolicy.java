package com.bank.aird.ai;

import com.bank.aird.enums.SkillStageEnum;

import java.util.Set;

/**
 * 阶段级真实 AI 开关（<b>路由与徽标的唯一真源</b>）。
 *
 * <p><b>为什么需要这个类（v1.2 终验 D5/B 方案）</b>：在改造前，真实/演示的判定割裂成两处——
 * {@code AiGatewayRouter} 只看全局 {@link AiMode}，而 {@link AiRuntimeStatusService} 另有一份
 * {@code REAL_STAGES} 名单只用于渲染徽标。<b>结果是徽标与行为必然不一致</b>：</p>
 * <ul>
 *   <li>REAL 模式下 ⑤⑥⑦⑧⑨⑩ 实际走的是 {@link RealAiGateway}，徽标却说它们"演示中"；</li>
 *   <li>而 ③ 真跑过真实调用，徽标又把它算进"演示中"（保守少报）。</li>
 * </ul>
 *
 * <p>把名单提到这里、让<b>路由与展示共用同一份</b>之后，"页面上说的"与"代码里做的"成为同一事实，
 * 不可能再对不上。</p>
 *
 * <p><b>新增阶段时的纪律</b>：先确认该阶段的<b>生成入口</b>（不是解析容错判断）已改为调用
 * {@code aiGateway}，并且真实模式下能稳定产出可解析结果，再把枚举加进 {@link #REAL_STAGES}；
 * 否则用户会频繁撞失败。</p>
 */
public final class AiStagePolicy {

    /**
     * 本轮真正走真实模型的阶段。
     *
     * <p><b>⑤ 代码生成已经打通并在名单内</b>：{@code PlatformGenCoordinator.generateArtifacts} 不再拼模板，
     * 它按特性故事逐个调 {@code aiGateway.fileResults}，拿到模型给出的 {@code files[]}，经
     * {@code ModelArtifactAdapter} 逐条校验（路径可信、内容非空、{@code changeType} 可定）之后
     * 才交给 {@code CommitPublisher} 落进仓库。commit message 的 {@code SkillMeta} 取自同一次调用的
     * {@code AiRunMeta}，与 {@code skill_execution_log.model_name} 同源——「已推送」这句话背后
     * 因此确实是模型的产物，且能一路追到模型原文。</p>
     *
     * <p><b>⑥⑦⑧⑨⑩ 仍不在这里，各有各的原因，别再拿旧理由套：</b></p>
     * <ol>
     *   <li><b>⑧ 测试报告没有执行器</b>：平台无法真的跑测试/跑接口用例，⑧ 也就聚合不出真实 metrics。
     *       把它放进真实名单，只会得到「AI 说通过了」而没有任何执行证据，比走 Mock 更危险。
     *       （口径见 PRD：覆盖率与测试结论的唯一来源是客户 CICD 或开发人员本机报告，
     *       平台只做接收 → 校验 → 展示。）</li>
     *   <li><b>⑥ 单测生成 / ⑦ 接口案例生成的产物不落仓库</b>：它们走
     *       {@code AutoLoopOrchestrator → aiGateway.fileResults}，结果只写 {@code artifact_result} 表。
     *       这与 ⑤ 改造前的形态相同，而 ⑤ 之所以能做，是因为它有一条真的会提交仓库的路径
     *       （{@code PlatformGenCoordinator}）可以接上。</li>
     *   <li><b>⑥⑦ 缺的不是网关，是落盘位置</b>：它们的生成入口已经走门面了，但「单测和接口用例
     *       落到哪个目录、跟哪份代码一起提交」这个问题没答案。打开真实模型只会让
     *       「AI 说生成了单测」与「仓库里没有单测」并存——比保持 Mock 更难向用户解释。
     *       这是一块独立的工作，不是调名单。</li>
     * </ol>
     *
     * <p><b>补一条实现边界</b>：{@code gitLabSyncService.createBranch} 已按 {@code repo.provider}
     * 路由，所以 GitHub 侧是通的；但 {@code GitLabApiClient} 只支持 v4，若要覆盖老版 GitLab
     * 仍需另补。</p>
     *
     * <p>在那之前，⑥⑦⑧⑨⑩ 在 REAL 模式下走 {@link MockAiGateway}——这是<b>可用的</b>，
     * 且徽标会如实标注"演示中"，用户不会被误导。</p>
     */
    public static final Set<SkillStageEnum> REAL_STAGES = Set.of(
            SkillStageEnum.REQUIREMENT_REVIEW,
            SkillStageEnum.SPEC_GENERATE,
            SkillStageEnum.SPEC_REVIEW,
            SkillStageEnum.FEATURE_STORY_GENERATE,
            SkillStageEnum.TEST_REPORT,
            // ⑤ 代码生成：产物现在真的会落进仓库，模型给出的每一个文件都要能被审计。
            // 走 Mock 就等于让「已推送」背后是一段没人写过的代码。
            SkillStageEnum.CODE_GENERATE,
            // ⑤ 内部第二步的评审。它从不出现在 delegate(stage) 的入参里——⑥ 的路由只看
            // CODE_GENERATE 一个枚举——所以把它加进来对路由是 no-op，只影响徽标。
            //
            // 不加的代价是「真跑过却说没跑」：2026-11-14 15:18–15:43 两次真实任务共 28 条留痕，
            // 其中 14 条是 CODE_REVIEW | REAL | deepseek-flash | SUCCESS，徽标却把 ⑥ 标成
            // 「演示中」。用户看到的是「这一步是模拟的」，而账上已经扣了 259,808 token。
            SkillStageEnum.CODE_REVIEW);

    private AiStagePolicy() {
    }

    /**
     * 该阶段在当前模式下是否走真实模型。
     *
     * @param mode            全局模式（{@link AiModeService#current()}）
     * @param stage           阶段；{@code null} 视为不在名单内（保守走 Mock）
     * @param forceMockSwitch {@code app.ai.default-mock=true} 时强制 Mock
     */
    public static boolean usesReal(AiMode mode, SkillStageEnum stage, boolean forceMockSwitch) {
        if (forceMockSwitch || mode != AiMode.REAL || stage == null) {
            return false;
        }
        return REAL_STAGES.contains(stage);
    }
}
