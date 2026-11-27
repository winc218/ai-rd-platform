package com.bank.aird.dto.acceptance;

import java.util.List;
import java.util.Map;

/**
 * 需求级验收核验汇总（{@code GET /requirements/{id}/acceptance-summary}）。设计 §4.2。
 *
 * <h3>为什么 counts 里 E、F 分开，而 blockingByPriorAccept 把它们合并</h3>
 * <p>「知道当时开关是关的」（E）与「不知道当时开没开」（F）是<b>两种事实</b>，所以要分开计数；
 * 但对用户来说要做的事完全相同（重新验收），所以对外只给一个合并的数
 * （{@code blockingByPriorAccept}）。这正是 PRD AC20 的双视图要求。</p>
 *
 * <h3>为什么 cBasisSplit 只拆 C 态</h3>
 * <p>PRD §4.0 禁令 1：C 态（已验收·有依据）内部还有"系统可核验"与"人工声明"两类，
 * 二者的可信度不同，界面上不能混成一个数。D 态本来就声明了不需要依据，拆它没有意义。</p>
 *
 * @param requirementId              需求主键
 * @param gateEnabled                本次查询时开关是开还是关（关闭态的响应不会出现——端点 404）
 * @param storyCount                 需求下（当前版本的）故事数
 * @param storiesWithoutAc           其中一条 AC 都没有的故事数（<b>不阻断</b>，但要能看见）
 * @param total                      AC 总数
 * @param accepted                   已验收的 AC 数（{@code acceptedAt != null}，比 gateSatisfied 宽）
 * @param gateSatisfiedCount         门禁满足的 AC 数（<b>= counts[C] + counts[D]</b>）。
 *                                   <p>它是<b>服务端下发的字段</b>，不是让前端自己按 counts 相加的派生量
 *                                   ——"两边各算一遍同一个数"迟早会分叉（前端算的与服务端判的不是同一件事时
 *                                   不会报错，只会显示一个与门禁不一致的数字）。恒等式见设计 §4.2。</p>
 * @param counts                     六态逐态计数（键为枚举名，七键齐全，没有的态也必须是 0 而不是缺键）
 * @param cBasisSplit                C 态再拆两类：{@code factual} / {@code manual}
 * @param blocking                   阻断门禁的 AC 全量清单（A/B/E/F/INCONSISTENT）
 * @param blockingByNoSprint         其中"所属故事未入迭代 → 没有验收入口"的条数
 * @param blockingByPriorAccept      其中"核验启用前完成、需重新验收"的条数（= counts[E] + counts[F]）
 * @param previousVersion            上一版的版本号（设计 §8.6 口径：{@code active=false} 且
 *                                   <b>小于当前版</b>的版本里最大的那个）。null = 没有上一版。
 *                                   <p>必须由服务端下发：前端原先自己从
 *                                   {@code GET /feature-versions} 推导同一件事，等于同一条口径有两份实现
 *                                   ——两份实现分叉时不会报错，只会出现"上一版 v3"指向一个不存在的版本。</p>
 * @param previousVersionHadAccepted 仅当 {@code blocking} 非空且 {@code accepted == 0} 时判定，其余为 null
 *                                   （不编造：没有依据判断就不给值）
 */
public record AcceptanceSummary(
        Long requirementId,
        boolean gateEnabled,
        int storyCount,
        int storiesWithoutAc,
        int total,
        int accepted,
        int gateSatisfiedCount,
        Map<String, Long> counts,
        Map<String, Integer> cBasisSplit,
        List<BlockingAc> blocking,
        int blockingByNoSprint,
        int blockingByPriorAccept,
        Integer previousVersion,
        Boolean previousVersionHadAccepted) {
}
