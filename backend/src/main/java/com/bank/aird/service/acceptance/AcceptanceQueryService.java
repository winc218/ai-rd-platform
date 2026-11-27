package com.bank.aird.service.acceptance;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.AcceptanceConfig;
import com.bank.aird.dto.acceptance.AcceptanceSummary;
import com.bank.aird.dto.acceptance.BlockingAc;
import com.bank.aird.entity.AcceptanceBasis;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcAcceptanceState;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 验收核验的汇总与门禁判定（只读）。设计 §4.2 / §5.2 / §5.3。
 *
 * <h3>两个公开入口，语义完全不同</h3>
 * <ul>
 *   <li>{@link #summary(Long)}：<b>数据</b>。七态计数、阻断清单、双视图拆分。</li>
 *   <li>{@link #assertGatePass(Requirement)}：<b>门禁</b>。只看 {@code blocking} 是否为空，
 *       不读依据内容、不读事实结论（PRD A2 / AC12）。</li>
 * </ul>
 *
 * <h3>关闭态的第一行必须是 return</h3>
 * <p>{@link #assertGatePass} 在开关关闭时<b>一次 AC 查询都不发</b>。这不是性能优化：
 * 关闭态的承诺是"与升级前逐字一致"，任何失败（连不上、脏数据、查超时）都会让一个
 * 本该成功的 ⑧ 确认变红。判据见 {@code AcceptanceReportGateTest} 的 D1b —— 它断言的是
 * 语义（关闭态不受 AC 状态影响），不是"没查库"。</p>
 */
@Service
public class AcceptanceQueryService {

    /** 409 文案里最多列几个 AC 编号（其余折叠成"…等 N 条"）。 */
    private static final int MESSAGE_CODE_LIMIT = 5;

    private final RequirementRepository requirementRepository;
    private final UserStoryRepository userStoryRepository;
    private final AcceptanceCriteriaRepository acRepository;
    private final AcBasisService acBasisService;
    private final AcceptanceConfig acceptanceConfig;

    public AcceptanceQueryService(RequirementRepository requirementRepository,
                                 UserStoryRepository userStoryRepository,
                                 AcceptanceCriteriaRepository acRepository,
                                 AcBasisService acBasisService,
                                 AcceptanceConfig acceptanceConfig) {
        this.requirementRepository = requirementRepository;
        this.userStoryRepository = userStoryRepository;
        this.acRepository = acRepository;
        this.acBasisService = acBasisService;
        this.acceptanceConfig = acceptanceConfig;
    }

    /**
     * 需求级汇总。
     *
     * <p><b>本方法不判开关</b>：它只负责"数据长什么样"。关闭态端点该 404 的口径由 Controller 决定，
     * 免得将来有人从内部调用它时意外收到"资源不存在"。</p>
     *
     * @param requirementId 需求主键
     * @return 汇总（{@code counts} 七键齐全，没有的态为 0）
     * @throws BusinessException 404：需求不存在
     */
    public AcceptanceSummary summary(Long requirementId) {
        Requirement requirement = requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        List<UserStory> stories = userStoryRepository.findByRequirementId(requirementId);
        List<Long> storyIds = stories.stream().map(UserStory::getId).toList();
        // 没有故事时不要发一条 `in :storyIds` 的空集合查询（H2/MySQL 行为不一致，且纯属浪费）
        List<AcceptanceCriteria> acs = storyIds.isEmpty() ? List.of()
                : acRepository.findByUserStoryIdIn(storyIds);

        Map<Long, List<AcceptanceBasis>> activeBasis = acBasisService.activeRows(acs);
        Map<String, Long> counts = new LinkedHashMap<>();
        for (AcAcceptanceState state : AcAcceptanceState.values()) {
            counts.put(state.name(), 0L);        // 七键齐全：缺键会让前端"某一态消失"而不是显示 0
        }
        Map<Long, UserStory> storyById = stories.stream()
                .collect(Collectors.toMap(UserStory::getId, story -> story,
                        (left, right) -> left, LinkedHashMap::new));

        int accepted = 0;
        int factualC = 0;
        int manualC = 0;
        List<BlockingAc> blocking = new ArrayList<>();

        for (AcceptanceCriteria ac : acs) {
            List<AcceptanceBasis> rows = activeBasis.getOrDefault(ac.getId(), List.of());
            AcAcceptanceState state = AcAcceptanceStates.classify(
                    ac.getStatus(), ac.getAcceptedAt(), ac.getAcceptRound(),
                    rows.size(), ac.getExemptAt(), ac.getGateAtAccept());
            counts.merge(state.name(), 1L, Long::sum);
            if (ac.getAcceptedAt() != null) {
                accepted++;
            }
            if (state == AcAcceptanceState.C_ACCEPTED_WITH_BASIS) {
                // C 态再拆两类（PRD §4.0 禁令 1）：只要有一条"系统可核验"的依据就算 factual
                if (rows.stream().anyMatch(row -> row.getKind() != null && row.getKind().isFactual())) {
                    factualC++;
                } else {
                    manualC++;
                }
            }
            if (!AcAcceptanceStates.gateSatisfied(state)) {
                // ★ 阻断判定**必须**问那个唯一的内核，不许在这里另写一份"哪些态算阻断"的清单。
                //   曾经这里是一份手写的 BLOCKING_STATES = {A, B, E, F, INCONSISTENT}，与
                //   `AcAcceptanceStates.gateSatisfied` 互为补集 —— 今天两者恰好同义，但那是**巧合**：
                //   M3 反证（把 gateSatisfied 放宽成"验收过就算"）当时**没能让任何门禁用例变红**，
                //   因为真正的放行/阻断走的是这份清单，改判据根本改不到它。
                //   两套口径并存时，"改坏了不会红"就是必然结果。
                UserStory story = storyById.get(ac.getUserStoryId());
                blocking.add(new BlockingAc(
                        ac.getId(),
                        ac.getCode(),
                        ac.getUserStoryId(),
                        story == null ? null : story.getCode(),
                        state.name(),
                        state.getLabel(),
                        story == null ? null : story.getSprintId(),
                        story != null && story.getSprintId() != null));
            }
        }

        long storiesWithoutAc = stories.stream().filter(story -> acs.stream()
                .noneMatch(ac -> ac.getUserStoryId().equals(story.getId()))).count();
        int blockingByNoSprint = (int) blocking.stream().filter(item -> !item.hasAcceptEntry()).count();
        int blockingByPriorAccept = (int) (counts.get(AcAcceptanceState.E_ACCEPTED_GATE_OFF.name())
                + counts.get(AcAcceptanceState.F_ACCEPTED_BEFORE_MECHANISM.name()));

        Map<String, Integer> cBasisSplit = new LinkedHashMap<>();
        cBasisSplit.put("factual", factualC);
        cBasisSplit.put("manual", manualC);

        long gateSatisfiedCount = counts.get(AcAcceptanceState.C_ACCEPTED_WITH_BASIS.name())
                + counts.get(AcAcceptanceState.D_ACCEPTED_EXEMPT.name());

        return new AcceptanceSummary(
                requirement.getId(),
                acceptanceConfig.isGateEnabled(),
                stories.size(),
                (int) storiesWithoutAc,
                acs.size(),
                accepted,
                (int) gateSatisfiedCount,
                counts,
                cBasisSplit,
                blocking,
                blockingByNoSprint,
                blockingByPriorAccept,
                previousVersion(requirementId),
                previousVersionHadAccepted(requirementId, blocking, accepted));
    }

    /**
     * 上一版的版本号（设计 §8.6 口径）：{@code active=false} 且<b>小于当前版</b>的版本里最大的那个。
     *
     * <p><b>为什么"小于当前版"不能省</b>：④ 重新生成会产生 version+1 的新版，
     * 但历史版本行整行保留（铁律禁止物理删除）。若只取"历史版里的最大号"，
     * 在"当前版是 v1、库里还躺着 v2/v3"（回滚/多次重生成后切回旧版）时，
     * 会给用户指向一个<b>比当前版更新</b>的版本，而那句话说的是「上一版」。</p>
     *
     * <p><b>口径只看 {@code active} 标记与版本号，不读时间戳、不读配置</b>（A5：不推断）。</p>
     *
     * @param requirementId 需求主键
     * @return 上一版版本号；没有历史版本 / 历史版本都不小于当前版时返回 null
     */
    private Integer previousVersion(Long requirementId) {
        List<UserStory> versions = userStoryRepository.findAllVersionsByRequirementId(requirementId);
        Integer current = versions.stream()
                .filter(UserStory::isActiveVersion)
                .map(UserStory::getVersion)
                .filter(Objects::nonNull)
                .min(Integer::compareTo)
                .orElse(null);
        if (current == null) {
            return null;
        }
        return versions.stream()
                .filter(story -> !story.isActiveVersion())
                .map(UserStory::getVersion)
                .filter(version -> version != null && version < current)
                .max(Integer::compareTo)
                .orElse(null);
    }

    /**
     * 单个故事的验收计数（迭代详情表格行内的拆分用）。设计 §9 D21/AC22。
     *
     * <h3>为什么行内那个 {@code 验收 x/y} 会骗人</h3>
     * <p>{@code x}/{@code y} 来自 {@code acceptedBy != null}（{@code SprintService.acAccepted}），
     * 它<b>不区分那次验收发生在开关的哪个状态</b>。于是一种情况会显示成"全绿而门禁拦"：
     * 10 条全勾过、其中 2 条是关闭期验收的（E 态）→ 行内 {@code 10/10}，⑧ 却拒绝。
     * 所以行内必须同时给出「带依据 a / 待重验收 b」，而 {@code a} 用的是门禁口径（C+D），
     * 与 {@code acceptanceSummary.gateSatisfiedCount} 同一套判定（{@link AcAcceptanceStates#classify}）。
     *
     * <h3>关闭态返回 null</h3>
     * <p>{@code null} = "本部署没有这套数据"，调用方据此<b>一个字段都不加</b>
     * ——关闭态 {@code toStoryCardVO} 的键集合必须与改造前逐字段相同。
     *
     * @param story 故事
     * @return 开启态返回两个计数；关闭态返回 null
     */
    public StoryGateCounts storyGateCounts(UserStory story) {
        if (!acceptanceConfig.isGateEnabled() || story == null) {
            return null;
        }
        List<AcceptanceCriteria> acs = acRepository.findByUserStoryIdOrderByCodeAsc(story.getId());
        if (acs.isEmpty()) {
            return new StoryGateCounts(0, 0);
        }
        Map<Long, Integer> activeCounts = acBasisService.activeCounts(acs);
        int satisfied = 0;
        int priorAccept = 0;
        for (AcceptanceCriteria ac : acs) {
            AcAcceptanceState state = AcAcceptanceStates.classify(
                    ac.getStatus(),
                    ac.getAcceptedAt(),
                    ac.getAcceptRound(),
                    activeCounts.getOrDefault(ac.getId(), 0),
                    ac.getExemptAt(),
                    ac.getGateAtAccept());
            if (AcAcceptanceStates.gateSatisfied(state)) {
                satisfied++;
            } else if (state == AcAcceptanceState.E_ACCEPTED_GATE_OFF
                    || state == AcAcceptanceState.F_ACCEPTED_BEFORE_MECHANISM) {
                priorAccept++;
            }
        }
        return new StoryGateCounts(satisfied, priorAccept);
    }

    /**
     * 单个故事的门禁计数（{@link #storyGateCounts(UserStory)} 的产物）。
     *
     * @param gateSatisfied 满足门禁的条数（= 该故事 AC 里 C + D）
     * @param priorAccept   需重新验收的条数（= 该故事 AC 里 E + F）
     */
    public record StoryGateCounts(int gateSatisfied, int priorAccept) {
    }

    /**
     * "上一版本曾经有验收记录"——只在 {@code blocking} 非空且 {@code accepted == 0} 时判定。
     *
     * <p>用途：④ 重新生成会产生新版本故事，{@code FeatureVersionService.inheritClarifiedAcs}
     * 只搬澄清不搬验收，于是新版本 AC 全部回未验收。行为是对的（内容可能已变），
     * 但用户会以为"昨天验过的今天没了"。此时给一句解释，<b>仅当确实有上一版验收记录</b>——
     * 没有就返回 null，<b>不编造</b>。</p>
     *
     * @return true = 上一版本确有已验收的 AC；null = 不适用（blocking 为空、或已有验收、或没有历史版本）
     */
    private Boolean previousVersionHadAccepted(Long requirementId, List<BlockingAc> blocking, int accepted) {
        if (blocking.isEmpty() || accepted != 0) {
            return null;
        }
        List<Long> previousStoryIds = userStoryRepository.findAllVersionsByRequirementId(requirementId).stream()
                .filter(story -> !story.isActiveVersion())
                .map(UserStory::getId)
                .toList();
        if (previousStoryIds.isEmpty()) {
            return null;
        }
        return acRepository.findByUserStoryIdIn(previousStoryIds).stream()
                .anyMatch(ac -> ac.getAcceptedAt() != null);
    }

    /**
     * ⑧ 门禁：阻断时抛 409，文案见 {@link #buildGateMessage}。
     *
     * <p><b>第一行必须是开关判断</b>：关闭态"不读 AC、不数 AC"。删掉这一行会让关闭态的
     * ⑧ 确认开始受 AC 状态影响（D1b 会红）。</p>
     *
     * @param requirement 待确认的需求（调用方已通过角色与状态校验）
     * @throws BusinessException 409：存在未满足门禁的 AC
     */
    public void assertGatePass(Requirement requirement) {
        if (!acceptanceConfig.isGateEnabled()) {
            return;
        }
        AcceptanceSummary summary = summary(requirement.getId());
        if (summary.blocking().isEmpty()) {
            return;
        }
        throw BusinessException.conflict(buildGateMessage(requirement, summary));
    }

    /**
     * 通过时的计数快照（写进 {@code stage_approval.acceptance_gate_snapshot_json}）。设计 §5.3。
     *
     * <p>关闭态<b>不调用</b>本方法：关闭态不统计，留一个 {@code 0} 会被读成"统计了，0 条未满足"。</p>
     *
     * @param requirementId 需求主键
     * @return 五个计数的有序 Map
     */
    public Map<String, Object> gateSnapshot(Long requirementId) {
        AcceptanceSummary summary = summary(requirementId);
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("totalAcs", summary.total());
        snapshot.put("withBasis", summary.counts().get(AcAcceptanceState.C_ACCEPTED_WITH_BASIS.name()));
        snapshot.put("exempt", summary.counts().get(AcAcceptanceState.D_ACCEPTED_EXEMPT.name()));
        snapshot.put("gateOffNeedsReaccept", summary.blockingByPriorAccept());
        snapshot.put("noAcStories", summary.storiesWithoutAc());
        return snapshot;
    }

    /**
     * 409 文案（<b>纯函数</b>，可单测，不必起容器）。设计 §5.2 定稿版：<b>七项 + 附注</b>。
     *
     * <h3>每一项只回答一个问题，且不许把别人的答案抄进来</h3>
     * <ol>
     *   <li><b>① 只负责识别是哪个需求</b>——编号 + 名称，<b>行内不许出现任何条数</b>。
     *       用户看完标题后的第一个决策是"工作量有多大"，而"需重新验收 K 条"就是那个量级；
     *       把它塞进标题行，等于让人先读完编号再回头找数字。所以条数全部下沉到 ②③。</li>
     *   <li><b>② 单独承载"需重新验收 K 条" + 补语「旧验收记录会保留，不会丢失」</b>。
     *       补语必须有：用户最怕的是"重新验收 = 之前的白做了"。</li>
     *   <li><b>③ 明细 + 四组分组计数</b>（未澄清 / 已澄清未验收 / 需重新验收 / 未入迭代）。
     *       四组分开是因为四件事要做的事不同。</li>
     *   <li><b>④ 未入迭代的处置指引</b>——<b>不含数字</b>：这一项讲"怎么办"，
     *       数字已经在 ③ 的第四组里给过了，重复一遍只会让长文案更难读。</li>
     *   <li><b>⑤ 找谁</b>：不同角色能做不同的事，说错人等于没提示。</li>
     *   <li><b>⑥ 去哪补</b>：澄清与验收在<b>两个不同页面</b>，必须分开说。</li>
     *   <li><b>⑦ 本次操作未改任何数据、可原地重试</b>。门禁在 {@code transition} 之前拦下，
     *       只有服务端知道"什么都没发生"——前端没法断言自己的请求没生效。少了这句，
     *       用户会反复点确认然后怀疑系统坏了。</li>
     * </ol>
     * <p>附注（无 AC 的故事数）<b>不计入七项</b>：它是提示性信息（门禁不因此拒绝），
     * 不是待办。混进编号会让用户以为那是个要修的问题。</p>
     *
     * @param requirement 需求
     * @param summary     汇总
     * @return 完整文案
     */
    static String buildGateMessage(Requirement requirement, AcceptanceSummary summary) {
        long a = summary.counts().get(AcAcceptanceState.A_NOT_CLARIFIED.name());
        long b = summary.counts().get(AcAcceptanceState.B_CLARIFIED_NOT_ACCEPTED.name());
        long prior = summary.blockingByPriorAccept();
        String codes = summary.blocking().stream()
                .limit(MESSAGE_CODE_LIMIT)
                .map(item -> item.acCode() + "(" + item.storyCode() + ")")
                .collect(Collectors.joining("、"));
        return "① 需求：「" + requirement.getCode() + " " + requirement.getTitle()
                + "」⑧ 测试报告确认未通过验收核验\n"
                + "② 其中 " + prior + " 条是在本核验启用之前完成的验收，当时不采集依据："
                + "开启核验后需要重新走一次带依据的验收（旧验收记录会保留，不会丢失）；\n"
                + "③ 未满足合计 " + summary.blocking().size() + " 条（未澄清 " + a + " 条、已澄清未验收 "
                + b + " 条、需重新验收 " + prior + " 条、未入迭代 " + summary.blockingByNoSprint()
                + " 条）；明细（全量见需求详情「验收核验」区）：" + codes
                + (summary.blocking().size() > MESSAGE_CODE_LIMIT
                ? "…等 " + summary.blocking().size() + " 条" : "") + "；\n"
                + "④ 未纳入任何迭代的故事当前没有验收入口：请先在「迭代管理」中纳入迭代，"
                + "再到「迭代详情」逐条验收；\n"
                + "⑤ 找谁：未澄清 → 需求管理员 / 开发人员（QA 无澄清权限）；"
                + "验收 → 演示会上由需求管理员 / 开发人员 / QA 操作；\n"
                + "⑥ 去哪补：需求详情「验收核验」区看全量清单，「迭代详情」页逐条验收；\n"
                + "⑦ 本次操作未改变任何数据：需求状态与审批记录均未变更，补齐后可原地重试。\n"
                + "附注：另有 " + summary.storiesWithoutAc() + " 个故事没有验收条件（不阻断本次确认）。";
    }
}
