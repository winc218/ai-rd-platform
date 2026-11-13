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
     * <p><b>为什么 ⑤⑥⑦⑧⑨⑩ 不在这里（有意为之，不是遗漏）</b>：</p>
     * <ul>
     *   <li>⑤ 代码生成+评审、⑥ 单测生成+验证、⑦ 接口案例+测试：{@link RealAiGateway#fileResults}
     *       的<b>评审步骤解析契约未完成</b>——模型返回的文件级结果里 {@code passed} 字段不稳定，
     *       解析链会降到 L5 并 fail-closed 抛异常，任务失败。此阶段真实化不在本批范围（第三批）。</li>
     *   <li>⑧⑨⑩：随 ⑤⑥⑦ 的自闭环链条一起，同上。</li>
     * </ul>
     * <p>按本名单路由后，这些阶段在 REAL 模式下会走 {@link MockAiGateway}——这是<b>可用的</b>，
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
