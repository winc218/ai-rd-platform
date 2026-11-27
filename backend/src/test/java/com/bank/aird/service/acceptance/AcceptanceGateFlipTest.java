package com.bank.aird.service.acceptance;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.AcceptanceConfig;
import com.bank.aird.dto.acceptance.AcDeclaration;
import com.bank.aird.dto.acceptance.AcceptanceSummary;
import com.bank.aird.dto.acceptance.BasisInput;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcAcceptanceState;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.AcceptanceBasisRepository;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.AcService;
import com.bank.aird.service.StageConfirmService;
import com.bank.aird.support.AcceptanceFixture;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 开关「从关到开」的切面断言（设计 §5.5 / §9 T-D 的 D12~D15）+ 两条 409 文案契约。
 *
 * <h3>为什么必须真的一开一关，而不是用两个 spring 上下文各测一半</h3>
 * <p>本轮最容易做成形式的判据就在这里。两个上下文（一个 {@code =false}、一个 {@code =true}）
 * 各自都能绿，但它们合起来<b>不证明任何"切换"行为</b>：切换路径上唯一的真问题是
 * "开启后，关闭期完成的验收算不算满足"。这个问题只有在<b>同一个需求、同一批数据、
 * 同一条 {@code stage_approval} 序列</b>里才问得出来。所以本类固定用<b>关闭态</b>的上下文，
 * 在方法内改 {@link AcceptanceConfig} 的开关（{@code @Data} 生成的 setter），
 * 并在 {@link #restoreGateFlag()} 里还原——否则这个单例会污染同一 JVM 里后面所有用例。
 *
 * <h3>D12 必须带反向控制（lead 明确要求）</h3>
 * <p>只断言"被拒"是无效判据：被拒可能来自任何原因（数据没造对、状态不是 ⑧、
 * 别的门禁拦的）。所以 {@link #d12ClosedStateAcceptanceBlocksGateAfterEnabling()} 先用
 * <b>同一份汇总</b>算出"若把关闭期验收（E/F）也算作满足，则未满足数 = 0"，
 * 再断言实际实现算出 3 条并拒绝。前半句证明"这条门禁真的只是因为 E 才拦"，
 * 后半句才是"它确实拦了"。真实变异证据（把 {@code gateSatisfied} 放宽成"验收过就算" →
 * 本用例必红）在交付报告的 M3 段。
 *
 * <h3>两条文案契约为什么落在本类</h3>
 * <p>它们都是本任务（T05）新增的守卫，且都直接决定<b>前端能不能识别这个 409</b>：
 * <ol>
 *   <li><b>首字符必须是 {@code ①}</b>：前端 {@code isGateConflict} 只认"409 + 首行 {@code ①}"
 *       （{@code utils/acceptanceGate.ts}）。首字符哪天变成 {@code 1.}、或者被人加了一行抬头，
 *       前端识别会<b>静默失效</b>——不报错，只是 409 被弹成通用错误。
 *       而"某一行以 ① 开头"的既有断言照样绿（它找的是"有一行以 ① 开头"）。</li>
 *   <li><b>超过 5 条必须有「…等 N 条」</b>：既有断言只验"含编号"。若截断逻辑丢了，
 *       12 条会把整句撑爆而测试是绿的。</li>
 * </ol>
 */
@SpringBootTest
@Transactional
class AcceptanceGateFlipTest {

    private static final Long SPRINT_ID = 7_777_101L;

    /** 409 文案里最多列几个 AC 编号（与 {@code AcceptanceQueryService.MESSAGE_CODE_LIMIT} 对齐）。 */
    private static final int CODE_LIMIT = 5;

    @Autowired
    private StageConfirmService stageConfirmService;
    @Autowired
    private AcceptanceQueryService queryService;
    @Autowired
    private AcService acService;
    @Autowired
    private AcceptanceCriteriaRepository acRepository;
    @Autowired
    private AcceptanceBasisRepository basisRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private AcceptanceConfig acceptanceConfig;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private EntityManager entityManager;

    private Long operatorId;
    private com.bank.aird.entity.User qa;
    private boolean originalGateEnabled;

    @BeforeEach
    void switchOff() {
        originalGateEnabled = acceptanceConfig.isGateEnabled();
        // 从"关"开始：关闭期完成的验收只能在关闭态产生（开启态写路径会 409/400 挡住）
        acceptanceConfig.setGateEnabled(false);
        operatorId = AcceptanceFixture.user(userRepository, "reqm").getId();
        qa = AcceptanceFixture.user(userRepository, "qa");
    }

    /**
     * 还原开关。
     *
     * <p>这一行不是清理癖好：{@link AcceptanceConfig} 是单例 bean，改它等于改后续<b>所有</b>
     * 共用同上下文里还没跑的用例（默认关闭态的用例会因为开关是开而大面积变红，
     * 且失败信息完全指不到根因）。失败时也必须还原，所以放在 {@code @AfterEach}。
     */
    @AfterEach
    void restoreGateFlag() {
        acceptanceConfig.setGateEnabled(originalGateEnabled);
    }

    // ---------------------------------------------------------------- 夹具

    /** 一条"⑧ 待确认"的需求。 */
    private Requirement requirement(String tag) {
        return AcceptanceFixture.reportPending(requirementRepository, tag);
    }

    /** 造一条故事 + 一条已澄清 AC（一条故事一条 AC：验收要求故事内全澄清）。 */
    private AcceptanceCriteria clarifiedStoryAc(Requirement requirement, String tag) {
        UserStory story = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                SPRINT_ID, tag);
        AcceptanceCriteria ac = AcceptanceFixture.acOfStory(acRepository, story, tag,
                AcStatus.CLARIFIED, operatorId);
        return acService.getOrThrow(ac.getId());
    }

    /** 关闭态验收（不表态 → 写 {@code gate_at_accept = GATE_OFF}，这就是 E 态的来路）。 */
    private AcceptanceCriteria acceptWhileGateOff(Long acId) {
        acService.accept(acId, operatorId);
        return acService.getOrThrow(acId);
    }

    /** 开启态"取消 + 带依据重新验收"（重复验收在开启态是 409，见 C13a，所以必须先取消）。 */
    private void reacceptWithBasis(Long acId, String remark) {
        acService.unaccept(acId, operatorId);
        acService.accept(acId, operatorId, new AcDeclaration(
                List.of(new BasisInput("MANUAL", null, "重新验收：" + remark, null)), null));
    }

    /** 造一条需求 + N 条"关闭期验收"（E 态）的 AC。 */
    private Requirement requirementWithGateOffAccepted(String tag, int count) {
        Requirement requirement = requirement(tag);
        for (int i = 0; i < count; i++) {
            acceptWhileGateOff(clarifiedStoryAc(requirement, tag + "-" + i).getId());
        }
        return requirement;
    }

    private BusinessException expectGateConflict(Long requirementId) {
        BusinessException error = assertThrows(BusinessException.class, () ->
                        stageConfirmService.confirm(requirementId, "TEST_REPORT", qa, "确认"),
                "存在不满足门禁的 AC 时 ⑧ 必须被拒（关闭期验收的 E 态不算满足）");
        assertEquals(409, error.getCode(), "门禁拒绝必须是 409；实际：" + error.getMessage());
        return error;
    }

    private static String lineStartingWith(String message, String prefix) {
        for (String line : message.split("\n")) {
            if (line.startsWith(prefix)) {
                return line;
            }
        }
        throw new AssertionError("文案缺「" + prefix + "」那一行：" + message);
    }

    /** 消息里出现了几条 AC 编号（用来验证截断真的发生了）。 */
    private static List<String> codesInMessage(String message, List<String> codes) {
        return codes.stream().filter(message::contains).toList();
    }

    // ---------------------------------------------------------------- D12

    @Test
    @DisplayName("D12 关闭态验收 3 条 → 开启 → ⑧ 被拒；② 单列这 3 条且带「旧验收记录会保留」")
    void d12ClosedStateAcceptanceBlocksGateAfterEnabling() {
        Requirement requirement = requirementWithGateOffAccepted("d12", 3);
        List<String> codes = acRepository
                .findByUserStoryIdIn(userStoryRepository.findByRequirementId(requirement.getId())
                        .stream().map(UserStory::getId).toList())
                .stream().map(AcceptanceCriteria::getCode).sorted().toList();
        assertEquals(3, codes.size(), "夹具应造出 3 条 AC");

        // ---------- 前置：关的时候这 3 条都是 E 态（关闭期完成） ----------
        acceptanceConfig.setGateEnabled(true);
        AcceptanceSummary summary = queryService.summary(requirement.getId());
        assertEquals(3L, summary.counts().get(AcAcceptanceState.E_ACCEPTED_GATE_OFF.name()),
                "关闭态验收的结果必须是 E 态（gate_at_accept=GATE_OFF）；counts=" + summary.counts());
        assertEquals(0L, summary.counts().get(AcAcceptanceState.C_ACCEPTED_WITH_BASIS.name()));
        assertEquals(3, summary.blockingByPriorAccept(), "需重新验收的条数 = E + F = 3");
        assertEquals(3, summary.accepted(), "3 条都曾验收过（acceptedAt 非空 → 用户会看到 3/3）");
        assertEquals(0, summary.gateSatisfiedCount(), "门禁满足数必须是 0（E 不算满足）");
        // ★ 单一真值：阻断集必须**恰好是**满足集的补集。
        //   若有人在这里另写一份"哪些态算阻断"的清单（本仓真实发生过：BLOCKING_STATES），
        //   两份口径今天同义、改天分叉，而分叉时不会报错——只会让界面说"满足"、门禁说"不满足"。
        assertEquals(summary.total() - summary.gateSatisfiedCount(), summary.blocking().size(),
                "阻断集必须恰好是满足集的补集（两套口径不许各算一遍）：total=" + summary.total()
                        + " 满足=" + summary.gateSatisfiedCount()
                        + " 阻断=" + summary.blocking().size());

        // ---------- ★ 反向控制（前半句）：若把 E/F 当作满足，未满足数就会是 0 ----------
        long satisfiedIfRelaxed = summary.counts().get(AcAcceptanceState.C_ACCEPTED_WITH_BASIS.name())
                + summary.counts().get(AcAcceptanceState.D_ACCEPTED_EXEMPT.name())
                + summary.counts().get(AcAcceptanceState.E_ACCEPTED_GATE_OFF.name())
                + summary.counts().get(AcAcceptanceState.F_ACCEPTED_BEFORE_MECHANISM.name());
        assertEquals(summary.accepted(), (int) satisfiedIfRelaxed,
                "放宽口径 = 「验收过就算满足」，它必须恰好等于 accepted（否则下面的 0 不成立）");
        assertEquals(0, summary.total() - (int) satisfiedIfRelaxed,
                "★ 反向控制：若把关闭期验收当作满足，未满足数 = 0、⑧ 会被允许"
                        + "——所以下面那句「被拒」只可能来自 E 不算满足这一个原因");
        // 再排除"被别的组拦下"这种解释：A/B/未入迭代都为 0，唯一来源就是 E
        assertEquals(0L, summary.counts().get(AcAcceptanceState.A_NOT_CLARIFIED.name())
                + summary.counts().get(AcAcceptanceState.B_CLARIFIED_NOT_ACCEPTED.name())
                + summary.counts().get(AcAcceptanceState.INCONSISTENT.name()),
                "不得有 A/B/INCONSISTENT 参与阻断，否则「被拒」就不能归因到 E");
        assertEquals(0, summary.blockingByNoSprint(), "3 条故事都入了迭代（有验收入口）");

        // ---------- 实际（后半句）：同一个需求、同一份数据 → 被拒 ----------
        BusinessException error = expectGateConflict(requirement.getId());
        String message = error.getMessage();
        String line2 = lineStartingWith(message, "②");
        String line3 = lineStartingWith(message, "③");

        assertTrue(line2.contains("3 条"), "② 必须单独承载「需重新验收 3 条」：" + line2);
        assertTrue(line2.contains("旧验收记录会保留，不会丢失"),
                "② 必须带补语（用户最怕「重新验收 = 之前的白做了」）：" + line2);
        assertTrue(line3.contains("需重新验收 3 条"),
                "③ 的分组计数必须与 ② 同数（两处不一致时用户不知道该信哪个）：" + line3);
        assertTrue(line3.contains("未澄清 0 条"),
                "③ 的「未澄清」必须是 0 条（阻断不是澄清问题，否则「被拒」归因就不唯一）：" + line3);
        assertEquals(codes.size(), codesInMessage(message, codes).size(),
                "3 条编号都在截断上限内，必须全部列出：" + message);

        // 状态与审批：拒绝发生在 transition 之前，什么都没发生
        assertEquals(RequirementStatus.REPORT_PENDING_CONFIRM,
                requirementRepository.findById(requirement.getId()).orElseThrow().getStatus(),
                "409 后需求状态不得推进（可原地重试）");
        assertEquals(0, approvalsOf(requirement.getId()).size(), "409 不得写任何 ⑧ 审批行");
    }

    // ---------------------------------------------------------------- D13

    @Test
    @DisplayName("D13 这 3 条重新验收（带依据）后 ⑧ 通过：GATE_PASS + 快照非空")
    void d13ReacceptAllWithBasisThenPasses() {
        Requirement requirement = requirementWithGateOffAccepted("d13", 3);
        List<AcceptanceCriteria> acs = acsOf(requirement);
        acceptanceConfig.setGateEnabled(true);
        expectGateConflict(requirement.getId());

        for (AcceptanceCriteria ac : acs) {
            reacceptWithBasis(ac.getId(), ac.getCode());
        }

        AcceptanceSummary after = queryService.summary(requirement.getId());
        assertEquals(3L, after.counts().get(AcAcceptanceState.C_ACCEPTED_WITH_BASIS.name()),
                "重新验收（带依据）后必须全部是 C 态；counts=" + after.counts());
        assertEquals(0, after.blockingByPriorAccept(), "补齐后不应再需重新验收");
        assertEquals(3, after.gateSatisfiedCount(), "门禁满足数 = C + D = 3");

        Requirement confirmed = stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认");
        assertEquals(RequirementStatus.COMPLETED, confirmed.getStatus(), "补齐后 ⑧ 必须能确认");

        Map<String, Object> approval = approvalsOf(requirement.getId()).get(0);
        assertEquals("GATE_PASS", approval.get("acceptance_gate_result"),
                "开启且通过必须写 GATE_PASS（与关闭态的 GATE_OFF 区分得开）");
        String snapshot = (String) approval.get("acceptance_gate_snapshot_json");
        assertTrue(snapshot != null && !snapshot.isBlank(), "GATE_PASS 必须带计数快照：" + snapshot);
        assertTrue(snapshot.contains("\"totalAcs\":3"), "快照缺 totalAcs：" + snapshot);
        assertTrue(snapshot.contains("\"withBasis\":3"), "快照缺 withBasis：" + snapshot);

        // 旧的验收记录没有被删：AC 行还是原来那 3 行（id 未变），撤销只作废依据不动行
        assertEquals(acs.stream().map(AcceptanceCriteria::getId).sorted().toList(),
                acsOf(requirement).stream().map(AcceptanceCriteria::getId).sorted().toList(),
                "重新验收不得删行重建——AC 主键必须原样保留（依据/审计都挂在它上面）");
        assertEquals(2, acsOf(requirement).get(0).getAcceptRound(),
                "重新验收是新的一轮（acceptRound 从 1 → 2），不是「把第 1 轮改一遍」");
    }

    // ---------------------------------------------------------------- D13b（设计 D14 的口径）

    @Test
    @DisplayName("D13b 只补齐 3/4：口径不因「大部分已补」而放宽（仍需重新验收 1 条）")
    void d13bPartiallyReacceptedIsStillBlocked() {
        Requirement requirement = requirementWithGateOffAccepted("d13b", 4);
        List<AcceptanceCriteria> acs = acsOf(requirement);
        acceptanceConfig.setGateEnabled(true);

        // 只重做前 3 条，第 4 条故意不动（它同样是 GATE_OFF 验收的）
        for (int i = 0; i < 3; i++) {
            reacceptWithBasis(acs.get(i).getId(), acs.get(i).getCode());
        }

        AcceptanceSummary summary = queryService.summary(requirement.getId());
        assertEquals(1, summary.blockingByPriorAccept(),
                "★ 还剩 1 条就必须报 1 条：「大部分已补齐」不是放宽口径的理由。counts="
                        + summary.counts());
        assertEquals(3, summary.accepted() - summary.blockingByPriorAccept(),
                "已补齐 = accepted - 需重新验收");

        BusinessException error = expectGateConflict(requirement.getId());
        assertTrue(lineStartingWith(error.getMessage(), "②").contains("1 条"),
                "② 必须只说 1 条（不能因为前三条补了就说 0）：" + error.getMessage());
        assertFalse(lineStartingWith(error.getMessage(), "③").contains("未澄清 4 条"),
                "③ 的「未澄清」不该把已验收的算进去：" + error.getMessage());
    }

    // ---------------------------------------------------------------- D14

    @Test
    @DisplayName("D14 开关来回切（关→开→关→开）：任何一条 AC 的达标状态与 gate_at_accept 都不变")
    void d14FlippingSwitchDoesNotChangeAnyAcState() {
        Requirement requirement = requirement("d14");
        AcceptanceCriteria gateOff = acceptWhileGateOff(clarifiedStoryAc(requirement, "e").getId());
        AcceptanceCriteria notAccepted = clarifiedStoryAc(requirement, "b");

        Map<Long, String> statesAtFirstOn = null;
        Map<Long, String> rawAtFirstOn = null;

        // 关 → 开 → 关 → 开
        for (int phase = 0; phase < 4; phase++) {
            acceptanceConfig.setGateEnabled(phase % 2 == 1);
            if (!acceptanceConfig.isGateEnabled()) {
                continue;
            }
            Map<Long, String> states = classifyAll(requirement);
            Map<Long, String> raw = rawAcceptanceFacts(requirement);
            if (statesAtFirstOn == null) {
                statesAtFirstOn = states;
                rawAtFirstOn = raw;
                continue;
            }
            assertEquals(statesAtFirstOn, states,
                    "★ 开关来回切不得改变任何一条 AC 的达标状态（gate_at_accept 是历史事实，"
                            + "不随开关变，§5.5.3 禁令 3）");
            assertEquals(rawAtFirstOn, raw,
                    "★ 也不得有人趁机批量刷新 gate_at_accept / accept_round（禁令 3 的另一种违反形态）");
        }

        // 逐条再钉一次：E 仍是 E（仍需重新验收），B 仍是 B（从未验收）
        assertEquals(AcAcceptanceState.E_ACCEPTED_GATE_OFF.name(),
                statesAtFirstOn.get(gateOff.getId()), "关闭期验收的 AC 切回开启后仍是 E");
        assertEquals(AcAcceptanceState.B_CLARIFIED_NOT_ACCEPTED.name(),
                statesAtFirstOn.get(notAccepted.getId()), "从未验收的 AC 不得因为开关变化而变化");
        assertEquals(1, queryService.summary(requirement.getId()).blockingByPriorAccept(),
                "来回切之后仍需重新验收 1 条");
    }

    // ---------------------------------------------------------------- D15

    @Test
    @DisplayName("D15 开启 → 关闭 → ⑧ 确认成功：审批行 GATE_OFF、快照 SQL NULL")
    void d15TurningOffAfterOnWritesGateOffAndNullSnapshot() {
        Requirement requirement = requirement("d15");
        AcceptanceCriteria ac = clarifiedStoryAc(requirement, "c");
        // 先在开启态正常验收（C 态），证明「开过」这件事真的发生过
        acceptanceConfig.setGateEnabled(true);
        acService.accept(ac.getId(), operatorId, new AcDeclaration(
                List.of(new BasisInput("MANUAL", null, "关闭前的验收：" + ac.getCode(), null)), null));
        assertEquals(AcAcceptanceState.C_ACCEPTED_WITH_BASIS.name(),
                classifyAll(requirement).get(ac.getId()), "开启态验收后应为 C 态");

        // 关掉之后 ⑧ 必须能确认（关闭态不读 AC：E/F 都不阻断，何况这里全是 C）
        acceptanceConfig.setGateEnabled(false);
        Requirement confirmed = stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认");
        assertEquals(RequirementStatus.COMPLETED, confirmed.getStatus(), "关闭态 ⑧ 必须确认成功");

        // 用 JDBC 取原始列：必须真的是 NULL，不是 "" / "{}" / "0"
        entityManager.flush();   // 同上：JdbcTemplate 不触发 JPA flush
        Map<String, Object> row = jdbc.queryForMap(
                "select acceptance_gate_result, acceptance_gate_snapshot_json from stage_approval "
                        + "where requirement_id = ? and stage = 'TEST_REPORT' and action = 'APPROVE' "
                        + "order by operate_time desc", requirement.getId());
        assertEquals("GATE_OFF", row.get("acceptance_gate_result"),
                "关闭态留痕必须写 GATE_OFF（与 GATE_PASS 区分得开）：" + row);
        assertNull(row.get("acceptance_gate_snapshot_json"),
                "关闭态不得写快照——留一个 0/{{}} 会被读成「统计了，0 条未满足」：" + row);

        // 依据行不受影响（关闭不删、不作废）
        assertEquals(AcAcceptanceState.C_ACCEPTED_WITH_BASIS.name(),
                classifyAll(requirement).get(ac.getId()),
                "关掉开关不得改变已产生的依据与状态（它们是历史，也符合「依据不可删」）");
    }

    // ---------------------------------------------------------------- 文案契约（本轮新增两条）

    @Test
    @DisplayName("文案契约①：buildGateMessage 的首字符必须是 ①（前端 isGateConflict 只认这个）")
    void gateMessageStartsWithCircledOne() {
        Requirement requirement = requirementWithGateOffAccepted("msg-first", 2);
        acceptanceConfig.setGateEnabled(true);
        BusinessException error = expectGateConflict(requirement.getId());
        String message = error.getMessage();

        assertEquals('①', message.charAt(0),
                "首字符必须是圈号 ①：前端 `isGateConflict` 只认「409 + 首行 ①」。"
                        + "换成 1. 或在前面加一行抬头，前端识别会静默失效（不报错，只是弹成通用错误）。"
                        + "实际开头：「" + message.substring(0, Math.min(20, message.length())) + "」");
        long firstMarkLines = java.util.Arrays.stream(message.split("\n"))
                .filter(line -> line.startsWith("①")).count();
        assertEquals(1L, firstMarkLines,
                "全文只能有一行以 ① 开头（编号唯一，重排/重复都会让前端与用户对不上）：" + message);

        // 正面参照：⑦ 项一个不少、且没有第 ⑧ 项（"七项"是个数，不是形容词）
        for (String mark : new String[]{"①", "②", "③", "④", "⑤", "⑥", "⑦"}) {
            assertTrue(message.contains(mark), "缺第 " + mark + " 项：" + message);
        }
        assertFalse(message.contains("⑧ 未"), "不许有第八项（附注不占编号）：" + message);

        // 同一个方法上再验一次纯函数入口（不依赖 ⑧ 的调用路径）
        AcceptanceSummary summary = queryService.summary(requirement.getId());
        String direct = AcceptanceQueryService.buildGateMessage(
                requirementRepository.findById(requirement.getId()).orElseThrow(), summary);
        assertEquals(message, direct, "buildGateMessage 必须是纯函数：同样入参同一句话（便于单测锚定）");
    }

    @Test
    @DisplayName("文案契约②：超过 5 条必须截断成「…等 N 条」，5 条以内必须全列")
    void gateMessageTruncatesBeyondCodeLimit() {
        // ---------- 12 条 → 只列 5 条 + 「…等 12 条」 ----------
        Requirement many = requirement("msg-truncate");
        for (int i = 0; i < 12; i++) {
            UserStory story = AcceptanceFixture.sprintStory(userStoryRepository, many.getId(),
                    SPRINT_ID, "trunc-" + i);
            AcceptanceFixture.acOfStory(acRepository, story, "trunc-" + i, AcStatus.NOT_CLARIFIED, null);
        }
        acceptanceConfig.setGateEnabled(true);
        List<String> manyCodes = acsOf(many).stream().map(AcceptanceCriteria::getCode).toList();
        assertEquals(12, manyCodes.size());

        String message = expectGateConflict(many.getId()).getMessage();
        assertTrue(message.contains("…等 12 条"),
                "★ 超过 " + CODE_LIMIT + " 条必须出现「…等 12 条」：截断逻辑丢了的话整句会被 12 条编号撑爆，"
                        + "而「含编号」这种断言照样绿：" + message);
        assertEquals(CODE_LIMIT, codesInMessage(message, manyCodes).size(),
                "只许列前 " + CODE_LIMIT + " 条编号，实际列了："
                        + codesInMessage(message, manyCodes));

        // ---------- 3 条 → 全列、且不得出现截断标记（正向控制） ----------
        // 关闭期验收只能在关闭态产生（开启态写路径要求表态），所以先关一次开关造数据
        acceptanceConfig.setGateEnabled(false);
        Requirement few = requirementWithGateOffAccepted("msg-few", 3);
        acceptanceConfig.setGateEnabled(true);
        List<String> fewCodes = acsOf(few).stream().map(AcceptanceCriteria::getCode).toList();
        String shortMessage = expectGateConflict(few.getId()).getMessage();
        assertEquals(3, codesInMessage(shortMessage, fewCodes).size(),
                "5 条以内必须全列（否则「…等」就成了无条件的恒真文案）：" + shortMessage);
        assertFalse(shortMessage.contains("…等"),
                "3 条不该出现截断标记（这条是上一条的正向控制）：" + shortMessage);
        assertNotEquals(message, shortMessage, "两批数据的文案不可能一字不差");
    }

    // ---------------------------------------------------------------- helpers

    private List<AcceptanceCriteria> acsOf(Requirement requirement) {
        List<Long> storyIds = userStoryRepository.findByRequirementId(requirement.getId()).stream()
                .map(UserStory::getId).toList();
        return acRepository.findByUserStoryIdIn(storyIds);
    }

    private List<Map<String, Object>> approvalsOf(Long requirementId) {
        // ★ 必须先 flush：审批行是经 JPA 写入的一级缓存里的待写变更，JdbcTemplate 走的是
        //   原生连接，**不会**触发 Hibernate flush。少了这一行，"刚写好的审批行查不到"，
        //   断言会以 EmptyResult / 空列表的形式红，而实现其实是对的。
        entityManager.flush();
        return new ArrayList<>(jdbc.queryForList(
                "select acceptance_gate_result, acceptance_gate_snapshot_json from stage_approval "
                        + "where requirement_id = ? and stage = 'TEST_REPORT' and action = ?",
                requirementId, StageAction.APPROVE.name()));
    }

    /** 逐条 `classify` 一次（与 {@code /acs} 的条件扩展用的是同一个判定内核）。 */
    private Map<Long, String> classifyAll(Requirement requirement) {
        List<AcceptanceCriteria> acs = acsOf(requirement);
        Map<Long, String> states = new LinkedHashMap<>();
        for (AcceptanceCriteria ac : acs) {
            int activeBasis = ac.getAcceptRound() == null ? 0
                    : basisRepository.findByAcIdAndAcceptRoundAndVoidedByUnacceptFalseOrderBySeqAsc(
                            ac.getId(), ac.getAcceptRound()).size();
            states.put(ac.getId(), AcAcceptanceStates.classify(
                    ac.getStatus(),
                    ac.getAcceptedAt(),
                    ac.getAcceptRound(),
                    activeBasis,
                    ac.getExemptAt(),
                    ac.getGateAtAccept()).name());
        }
        return states;
    }

    /**
     * 一次验收动作写下的三个事实（{@code accepted_at} / {@code accept_round} / {@code gate_at_accept}）。
     *
     * <p>为什么不直接比 {@code classify} 的结论：结论是派生的，可能"恰好"不变，
     * 而这三列<b>是历史事实本身</b>。禁令 3 禁止的正是"在 unaccept/accept 之外改写它"。</p>
     */
    private Map<Long, String> rawAcceptanceFacts(Requirement requirement) {
        Map<Long, String> facts = new java.util.TreeMap<>();
        for (AcceptanceCriteria ac : acsOf(requirement)) {
            facts.put(ac.getId(), (ac.getAcceptedAt() == null ? "-" : ac.getAcceptedAt().toString())
                    + "/" + ac.getAcceptRound()
                    + "/" + (ac.getGateAtAccept() == null ? "null" : ac.getGateAtAccept().name()));
        }
        return facts;
    }
}
