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
     * <p><b>为什么 ⑤⑥⑦⑧⑨⑩ 不在这里（有意为之，不是遗漏）</b>——注意：<b>不是解析契约问题</b>。
     * 早先这里写的理由是「评审步骤解析契约未完成」，那个理由<b>已经过期</b>：本批的
     * {@link SkillOutputAdapter#mergeFileVerdicts}（{@code RealAiGateway.fileResults} 已接线）
     * 补的正是那块契约，⑤⑥⑦ 的模型输出现在已经能正确绑定。继续拿旧理由判断范围会得出错误结论。</p>
     *
     * <p>现在真正的阻塞是<b>两条能力缺失</b>，都与「解析」无关：</p>
     * <ol>
     *   <li><b>没有执行器</b>：平台无法真的跑测试/跑接口用例，⑧ 也就聚合不出真实 metrics。
     *       把它放进真实名单，只会得到「AI 说通过了」而没有任何执行证据，比走 Mock 更危险。</li>
     *   <li><b>管线产物不落仓库</b>：⑤ 走 {@code AutoLoopOrchestrator:117 → aiGateway.fileResults}，
     *       结果只写 {@code artifact_result} 表，这条路径<b>完全不涉及仓库</b>。另一条真能提交仓库的路径
     *       （{@code PlatformGenCoordinator:175 generateArtifacts → gitLabSyncService.createBranch
     *       → CommitPublisher}，provider 路由到 {@code GitHubApiClient} 时 GitHub 仓库亦可实测建分支/提交/PR）
     *       提交进去的是<b>模板字符串</b>，与 AI 对话无关：{@code generateArtifacts:360-381} 只拼两个类
     *       （{@code Gen<repoKeyHash>Service} 与 {@code Gen<repoKeyHash>Controller}），
     *       方法体是 {@code public void execute() {}} 这样的<b>空实现</b>，包名取 RAG 命中项的
     *       modulePath、类名后缀取 {@code repoKey.hashCode()}——全程<b>确定性拼装</b>，没有任何模型调用。
     *       它的 commit message 自己写的是 {@code SkillMeta("code_generate","1.0.0","template-local")}，
     *       即如实标注「不是我生成的」。<b>两条能力目前没有通路连接</b>：管线 ⑤ 的真实产物永远不会
     *       走到路径二，把⑤⑥⑦ 打开会得到「真实产物躺在库里、仓库里是模板代码」的割裂状态——
     *       比保持 Mock 更难向用户解释。</li>
     * </ol>
     *
     * <p>把这两条打通是第三批的核心工作量，不是调参。补充两点实现边界，改动前先看：</p>
     * <ul>
     *   <li>路径二当前走的是 {@code gitLabSyncService.createBranch} 这层，它已按 {@code repo.provider}
     *       路由，所以 GitHub 侧是通的；但 {@code GitLabApiClient} 只支持 v4，若要覆盖老版 GitLab
     *       仍需另补。</li>
     *   <li>打通的形态不是「让⑤直接调 PlatformGenCoordinator」，而是要把 {@code generateArtifacts}
     *       的输入换成模型产物、并把落库（{@code artifact_result}）与落仓（{@code CommitPublisher}）
     *       放在同一个事务语义下——否则会出现「库里有、仓库里没有」或反之的半截状态。</li>
     * </ul>
     *
     * <p>在那之前，这些阶段在 REAL 模式下走 {@link MockAiGateway}——这是<b>可用的</b>，
     * 且徽标会如实标注"演示中"，用户不会被误导。</p>
     */
    public static final Set<SkillStageEnum> REAL_STAGES = Set.of(
            SkillStageEnum.REQUIREMENT_REVIEW,
            SkillStageEnum.SPEC_GENERATE,
            SkillStageEnum.SPEC_REVIEW,
            SkillStageEnum.FEATURE_STORY_GENERATE,
            SkillStageEnum.TEST_REPORT);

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
