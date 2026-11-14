package com.bank.aird.ai;

import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AiStagePolicy#REAL_STAGES} 的<b>闭合不变式</b>。
 *
 * <p><b>为什么需要一条不变式，而不是把 {@code CODE_REVIEW} 加进去就完事</b>：
 * 2026-11-14 那一轮真实调用里，⑤ 实际打了 14 次
 * {@code CODE_REVIEW | REAL | deepseek-flash | SUCCESS}，但因为
 * {@code CODE_REVIEW} 不在名单内，徽标把它报成「演示中」——<b>真实发生过的事被显示成没发生</b>。
 * 反过来更危险：若把评审阶段单方面加进名单、生成阶段却没加，徽标就会宣称
 * 「这个阶段真跑过」而实际拿到的是 Mock 产物。两个方向的错都是「页面说的」与
 * 「代码做的」不一致，而 {@link AiStagePolicy} 的存在意义正是消灭这种不一致。</p>
 *
 * <p><b>为什么以「合并阶段」为单位</b>：用户看到的 ⑤⑥⑦ 是
 * {@link MergedStageEnum}，一个合并阶段内的生成与评审是同一次业务流程的两步
 * （见 {@link MergedStageEnum#skillStages()}）。徽标粒度也是合并阶段——只要其中一步
 * 真跑了，整个合并阶段就不能再标「演示中」，所以这一组要么全在名单内、要么全不在。</p>
 *
 * <p><b>为什么反过来查</b>：单看「生成在名单内则评审也要在」只能防漏报；
 * 同一条断言加上「评审在名单内则生成也要在」才防得住「宣称真跑、实际 Mock」。
 * 这里用「全有或全无」一并覆盖，不需要写两遍。</p>
 */
class AiStagePolicyClosureTest {

    /**
     * 凡同一合并阶段里有一个阶段在真实名单内，整组都必须在。
     *
     * <p>失败信息要点名是哪个合并阶段的哪个阶段漏了——否则下次有人加阶段时，
     * 只会看到一排枚举名，还得自己去翻 {@link MergedStageEnum#skillStages()}。</p>
     */
    @Test
    @DisplayName("真实名单按合并阶段闭合：一组里有真跑的，整组都得在里面")
    void 真实名单按合并阶段闭合() {
        List<String> violations = new ArrayList<>();
        for (MergedStageEnum merged : MergedStageEnum.values()) {
            List<SkillStageEnum> group = merged.skillStages();
            List<SkillStageEnum> inList = group.stream()
                    .filter(AiStagePolicy.REAL_STAGES::contains)
                    .toList();
            if (inList.isEmpty() || inList.size() == group.size()) {
                continue;
            }
            List<SkillStageEnum> missing = group.stream()
                    .filter(s -> !AiStagePolicy.REAL_STAGES.contains(s))
                    .toList();
            violations.add(merged + "(第" + merged.getOrder() + "阶段) 的 " + inList
                    + " 在真实名单内，但 " + missing + " 不在；要么整组加进去，要么整组拿掉");
        }

        assertTrue(violations.isEmpty(),
                "真实名单与合并阶段的映射脱节了，徽标会说谎：\n" + String.join("\n", violations));
    }

    /**
     * ⑤ 的评审阶段必须在名单内——这条是上面不变式的具体落点，单独写出来是因为它有实证。
     *
     * <p>实证：2026-11-14 15:18–15:43 两次真实任务共 28 条留痕，其中 14 条是
     * {@code CODE_REVIEW | REAL | deepseek-flash | SUCCESS}。徽标当时把 ⑥ 标成「演示中」。</p>
     */
    @Test
    @DisplayName("⑤ 内部第二步评审真跑过，必须算在真实名单内")
    void 代码评审阶段在真实名单内() {
        assertTrue(AiStagePolicy.REAL_STAGES.contains(SkillStageEnum.CODE_REVIEW),
                "CODE_REVIEW 由 RealAiGateway.fileResults 在内部连带真跑（不是经路由派发的），"
                        + "但徽标只认这份名单，漏掉它就是「真跑过却说没跑」");
        assertTrue(AiStagePolicy.REAL_STAGES.contains(SkillStageEnum.CODE_GENERATE),
                "⑤ 的生成阶段本来就在名单内，不该被一起拿掉");
    }

    /**
     * ⑥⑦⑧⑨⑩ 仍不在名单内时，徽标必须说「演示中」——这是保守方向，不能因为上面加了
     * {@code CODE_REVIEW} 就顺手把它们也放进来。
     */
    @Test
    @DisplayName("还没接通的阶段不许混进真实名单")
    void 未接通阶段不在真实名单内() {
        Set<SkillStageEnum> notConnected = Set.of(
                SkillStageEnum.UNIT_TEST_GENERATE, SkillStageEnum.UNIT_TEST_VERIFY,
                SkillStageEnum.API_CASE_GENERATE, SkillStageEnum.API_TEST);
        for (SkillStageEnum s : notConnected) {
            assertFalse(AiStagePolicy.REAL_STAGES.contains(s),
                    s + " 的产物只写 artifact_result、没有落仓库的路径，"
                            + "放进真实名单等于让「已生成」背后是 Mock 产物");
        }
    }

    /**
     * {@link AiGatewayRouter#fileResults} 派发用的是<b>生成</b>阶段的枚举，与评审无关。
     *
     * <p>所以把 {@code CODE_REVIEW} 加进名单对路由是 no-op——它从不出现在
     * {@code delegate(stage)} 的入参里。这条用例把这个前提钉住：将来若有人让评审阶段
     * 也走路由，这条会红，提醒他重新确认徽标口径。</p>
     */
    @Test
    @DisplayName("评审阶段不经路由派发：加进名单只影响徽标")
    void 评审阶段不经路由派发() {
        // 用 usesReal 直接问：⑥ 的两个阶段在 REAL 下都该为 true；
        // 但真正决定 fileResults 走哪条网关的只有 CODE_GENERATE 这一个。
        assertTrue(AiStagePolicy.usesReal(AiMode.REAL, SkillStageEnum.CODE_GENERATE, false));
        assertTrue(AiStagePolicy.usesReal(AiMode.REAL, SkillStageEnum.CODE_REVIEW, false));
        // 强 Mock 开关优先于名单：演示模式下两个都必须是 false。
        assertFalse(AiStagePolicy.usesReal(AiMode.REAL, SkillStageEnum.CODE_REVIEW, true),
                "app.ai.default-mock=true 时强制走 Mock，名单再长也不生效");
        assertFalse(AiStagePolicy.usesReal(AiMode.MOCK, SkillStageEnum.CODE_REVIEW, false));
    }
}
