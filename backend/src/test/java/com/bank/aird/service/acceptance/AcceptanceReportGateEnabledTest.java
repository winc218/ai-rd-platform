package com.bank.aird.service.acceptance;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.acceptance.AcDeclaration;
import com.bank.aird.dto.acceptance.AcceptanceSummary;
import com.bank.aird.dto.acceptance.BasisInput;
import com.bank.aird.dto.acceptance.BlockingAc;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcAcceptanceState;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.enums.AcceptGateState;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.AcceptanceBasisRepository;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.AcService;
import com.bank.aird.service.StageConfirmService;
import com.bank.aird.support.AcceptanceFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ⑧ 门禁<b>开启态</b>（设计 §9 T-D 的 D4~D11、D18、D21）。{@code app.acceptance.gate.enabled=true}。
 *
 * <h3>夹具的骨架</h3>
 * <p>每条故事只放一条 AC。原因：服务的 {@code accept} 要求「该故事内全部 AC 已澄清」，
 * 一条故事里混放 A 态与 C 态是造不出来的（要先澄清 A 才能验收 C，那样就没有 A 态了）。
 * 一条故事一条 AC，才能把一个需求下的七种态并排放在同一屏。</p>
 *
 * <h3>为什么 E/F 只能直接落库</h3>
 * <p>E = 关闭期完成的验收、F = 机制启用前的验收，两种历史在<b>开启态</b>的写路径上都不会再产生。
 * 造它们必须直接改实体（并在用例里写明原因），否则下一个人会为了让用例变绿去放宽写路径。</p>
 */
@SpringBootTest(properties = "app.acceptance.gate.enabled=true")
@Transactional
class AcceptanceReportGateEnabledTest {

    private static final Long SPRINT_ID = 7_777_001L;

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
    private StageApprovalRepository approvalRepository;
    @Autowired
    private TestReportIngestRepository reportIngestRepository;

    private Long operatorId;
    private com.bank.aird.entity.User qa;

    @BeforeEach
    void setUp() {
        operatorId = AcceptanceFixture.user(userRepository, "reqm").getId();
        qa = AcceptanceFixture.user(userRepository, "qa");
    }

    // ---------------------------------------------------------------- 夹具

    private Requirement requirement(String tag) {
        return AcceptanceFixture.reportPending(requirementRepository, tag);
    }

    /** 造一条故事 + 一条指定状态的 AC，返回 AC。 */
    private AcceptanceCriteria acInState(Requirement requirement, String stateName, String tag) {
        UserStory story = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                SPRINT_ID, tag);
        AcStatus status = AcAcceptanceState.A_NOT_CLARIFIED.name().equals(stateName)
                ? AcStatus.NOT_CLARIFIED : AcStatus.CLARIFIED;
        AcceptanceCriteria ac = AcceptanceFixture.ac(acRepository, story.getId(), tag, status, operatorId);

        switch (AcAcceptanceState.valueOf(stateName)) {
            case C_ACCEPTED_WITH_BASIS -> acService.accept(ac.getId(), operatorId, new AcDeclaration(
                    List.of(new BasisInput("MANUAL", null, "人工声明：" + tag, null)), null));
            case D_ACCEPTED_EXEMPT -> acService.accept(ac.getId(), operatorId, new AcDeclaration(
                    null, new AcDeclaration.ExemptInput("本条为文案类验收条件，无独立产物可指")));
            case E_ACCEPTED_GATE_OFF -> writeAcceptanceDirectly(ac.getId(), AcceptGateState.GATE_OFF, 1);
            case F_ACCEPTED_BEFORE_MECHANISM -> writeAcceptanceDirectly(ac.getId(), null, null);
            case INCONSISTENT -> writeAcceptanceDirectly(ac.getId(), AcceptGateState.GATE_ON, 1);
            case A_NOT_CLARIFIED, B_CLARIFIED_NOT_ACCEPTED -> {
                // 未验收：什么都不做
            }
            default -> throw new IllegalArgumentException("夹具不支持的态: " + stateName);
        }
        return acService.getOrThrow(ac.getId());
    }

    /** 直接落库造"已验收"的历史形态（E / F / 护栏态），开启态写路径不会产出它们。 */
    private void writeAcceptanceDirectly(Long acId, AcceptGateState gate, Integer round) {
        AcceptanceCriteria entity = acService.getOrThrow(acId);
        entity.setAcceptedBy(operatorId);
        entity.setAcceptedAt(Instant.now());
        entity.setAcceptRound(round);
        entity.setGateAtAccept(gate);
        acRepository.save(entity);
    }

    /** 取以某编号开头的那一行（文案缺项时直接给出可读的失败信息）。 */
    private static String lineStartingWith(String message, String prefix) {
        for (String line : message.split("\n")) {
            if (line.startsWith(prefix)) {
                return line;
            }
        }
        throw new AssertionError("文案缺「" + prefix + "」那一行：" + message);
    }

    private Map<String, Long> countOf(AcceptanceSummary summary) {
        Map<String, Long> counts = new LinkedHashMap<>();
        summary.counts().forEach(counts::put);
        return counts;
    }

    // ---------------------------------------------------------------- D4/D5/D6

    @Test
    @DisplayName("D4~D6 阻断：七项文案齐全、状态不变、AST 审批行数为 0")
    void blockedConfirmKeepsStateAndWritesNoApproval() {
        Requirement requirement = requirement("blocked");
        AcceptanceCriteria a = acInState(requirement, "A_NOT_CLARIFIED", "a");
        AcceptanceCriteria b = acInState(requirement, "B_CLARIFIED_NOT_ACCEPTED", "b");

        BusinessException e = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认"));

        assertEquals(409, e.getCode(), "AC 未满足必须是 409；实际：" + e.getMessage());
        String msg = e.getMessage();

        // ---------- 逐项断言（七项 + 附注，逐行取） ----------
        String line1 = lineStartingWith(msg, "①");
        String line2 = lineStartingWith(msg, "②");
        String line3 = lineStartingWith(msg, "③");
        String line4 = lineStartingWith(msg, "④");
        String line5 = lineStartingWith(msg, "⑤");
        String line6 = lineStartingWith(msg, "⑥");
        String line7 = lineStartingWith(msg, "⑦");
        String note = lineStartingWith(msg, "附注");

        // ① 只负责识别需求：编号 + 名称，**行内不许有任何条数**
        assertTrue(line1.contains(requirement.getCode()) && line1.contains(requirement.getTitle()),
                "① 缺需求编号或名称：" + line1);
        assertFalse(line1.contains("条"),
                "① 行内不许出现任何条数（条数是 ②③ 的职责；混进标题等于让人先读编号再找数字）：" + line1);

        // ② 承载"需重新验收 K 条" + 补语「旧验收记录会保留，不会丢失」
        assertTrue(line2.contains("重新走一次带依据的验收"),
                "② 必须说清『重新走一次带依据的验收』（不是笼统的「再验一遍」）：" + line2);
        assertTrue(line2.contains("0 条"), "② 必须给出需重新验收的条数：" + line2);
        assertTrue(line2.contains("旧验收记录会保留，不会丢失"),
                "② 必须带补语：用户最怕『重新验收 = 之前的白做了』：" + line2);

        // ③ 明细 + 四组分组计数
        assertTrue(line3.contains("未满足合计 2 条"), "③ 缺合计：" + line3);
        for (String group : new String[]{"未澄清 1 条", "已澄清未验收 1 条",
                "需重新验收 0 条", "未入迭代 0 条"}) {
            assertTrue(line3.contains(group), "③ 缺分组计数「" + group + "」：" + line3);
        }
        assertTrue(line3.contains(a.getCode()), "③ 缺 AC 编号：" + line3);
        assertTrue(line3.contains("US-ACC-"), "③ 缺故事编号：" + line3);

        // ④ 处置指引，**不含数字**
        assertTrue(line4.contains("迭代管理"), "④ 必须指路到迭代管理：" + line4);
        assertFalse(line4.matches(".*[0-9].*"),
                "④ 是处置指引，数字已在 ③ 的第四组给过；重复一遍只会让长文案更难读：" + line4);

        // ⑤ 找谁（含 QA 无澄清权限）
        assertTrue(line5.contains("需求管理员 / 开发人员（QA 无澄清权限）"), "⑤ 缺找谁：" + line5);
        // ⑥ 去哪补（两个页面名都要有）
        assertTrue(line6.contains("需求详情") && line6.contains("迭代详情"), "⑥ 缺去哪补：" + line6);
        // ⑦ 本次操作未改任何数据、可原地重试
        assertTrue(line7.contains("本次操作未改变任何数据"), "⑦ 缺『未改任何数据』：" + line7);
        assertTrue(line7.contains("可原地重试"), "⑦ 缺『可原地重试』：" + line7);

        // 附注：无 AC 的故事数，**不计入七项**（不带圈号编号）
        assertTrue(note.contains("个故事没有验收条件（不阻断本次确认）"), "附注缺无 AC 故事数：" + note);
        assertFalse(note.matches("^[①-⑦].*"),
                "附注不能占用七项的编号：它是提示性信息（门禁不因此拒绝），不是待办：" + note);

        // D5：状态未推进
        assertEquals(RequirementStatus.REPORT_PENDING_CONFIRM,
                requirementRepository.findById(requirement.getId()).orElseThrow().getStatus(),
                "409 后需求必须仍是 ⑧ 待确认（可原地重试）");
        // D6：AST 审批行数为 0
        assertEquals(0, approvalRepository.findByRequirementIdOrderByOperateTimeAsc(requirement.getId())
                .stream().filter(row -> "TEST_REPORT".equals(row.getStage())
                        && row.getAction() == StageAction.APPROVE).count(),
                "409 不得写任何 ⑧ 审批行");
        assertNotNull(b.getCode());
    }

    // ---------------------------------------------------------------- D7/D8

    @Test
    @DisplayName("D7 补齐后放行：COMPLETED + GATE_PASS + 快照含 totalAcs/withBasis/noAcStories")
    void confirmPassesAfterAllSatisfied() {
        Requirement requirement = requirement("pass");
        acInState(requirement, "C_ACCEPTED_WITH_BASIS", "c");
        acInState(requirement, "D_ACCEPTED_EXEMPT", "d");
        // 一条没有任何 AC 的故事：不阻断，但要计数
        AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(), SPRINT_ID, "no-ac");

        Requirement saved = stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认");
        assertEquals(RequirementStatus.COMPLETED, saved.getStatus());

        StageApproval approval = approvalRepository
                .findTopByRequirementIdAndStageAndActionOrderByOperateTimeDescIdDesc(
                        requirement.getId(), "TEST_REPORT", StageAction.APPROVE)
                .orElseThrow(() -> new AssertionError("缺少 ⑧ 审批留痕"));
        assertEquals("GATE_PASS", approval.getAcceptanceGateResult(),
                "开启且通过必须写 GATE_PASS（与关闭态的 GATE_OFF 区分得开）");
        String snapshot = approval.getAcceptanceGateSnapshotJson();
        assertNotNull(snapshot, "GATE_PASS 必须带计数快照");
        assertTrue(snapshot.contains("\"totalAcs\":2"), "快照缺 totalAcs：" + snapshot);
        assertTrue(snapshot.contains("\"withBasis\":1"), "快照缺 withBasis：" + snapshot);
        assertTrue(snapshot.contains("\"exempt\":1"), "快照缺 exempt：" + snapshot);
        assertTrue(snapshot.contains("\"noAcStories\":1"), "快照缺 noAcStories（D8）：" + snapshot);

        // D8：无 AC 的故事不阻断
        assertEquals(1, queryService.summary(requirement.getId()).storiesWithoutAc());
    }

    // ---------------------------------------------------------------- D9（AC12 三条并排）

    @Test
    @DisplayName("D9 AC12 三条并排：有报告+依据 通过 / 无报告但依据齐备 同结论 / 有报告但缺依据 拒绝")
    void gateIgnoresFactVerdicts() {
        // ① 有 PASS 报告 + 报告依据 → 通过
        Requirement withReport = requirement("with-report");
        UserStory story1 = AcceptanceFixture.sprintStory(userStoryRepository, withReport.getId(),
                SPRINT_ID, "r1");
        AcceptanceCriteria ac1 = AcceptanceFixture.clarifiedAc(acRepository, story1.getId(), "r1");
        Long reportId = AcceptanceFixture.reportIngest(reportIngestRepository, withReport.getId(),
                TestReportIngest.ReceiptState.PASS);
        acService.accept(ac1.getId(), operatorId, new AcDeclaration(
                List.of(new BasisInput("REPORT_INGEST", reportId, null, null)), null));
        assertEquals(RequirementStatus.COMPLETED,
                stageConfirmService.confirm(withReport.getId(), "TEST_REPORT", qa, null).getStatus(),
                "① 有报告且依据齐备时必须通过");

        // ② 完全没有报告，但依据齐备（人工声明）→ 结论必须与①一致
        Requirement noReport = requirement("no-report");
        acInState(noReport, "C_ACCEPTED_WITH_BASIS", "nr");
        assertEquals(RequirementStatus.COMPLETED,
                stageConfirmService.confirm(noReport.getId(), "TEST_REPORT", qa, null).getStatus(),
                "② 没有报告但依据齐备，结论必须与①一致——门禁不读报告成立与否（PRD AC12）");

        // ③ 有 PASS 报告，但 AC 没有验收 → 拒绝
        Requirement reportNoBasis = requirement("report-no-basis");
        acInState(reportNoBasis, "B_CLARIFIED_NOT_ACCEPTED", "rnb");
        AcceptanceFixture.reportIngest(reportIngestRepository, reportNoBasis.getId(),
                TestReportIngest.ReceiptState.PASS);
        BusinessException e = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(reportNoBasis.getId(), "TEST_REPORT", qa, null));
        assertEquals(409, e.getCode(), "③ 有报告但缺依据必须拒绝；实际：" + e.getMessage());
    }

    // ---------------------------------------------------------------- D10

    @Test
    @DisplayName("D10 C/D 放行、A/B/E/F/INCONSISTENT 阻断（逐态遍历）")
    void onlyCAndDSatisfyGate() {
        for (AcAcceptanceState state : AcAcceptanceState.values()) {
            Requirement requirement = requirement("d10-" + state.name());
            acInState(requirement, state.name(), "d10-" + state.name().toLowerCase());
            AcceptanceSummary summary = queryService.summary(requirement.getId());
            boolean blocked = !summary.blocking().isEmpty();

            boolean expectBlocked = !AcAcceptanceStates.gateSatisfied(state);
            assertEquals(expectBlocked, blocked,
                    state.name() + " 的阻断判定错了（gateSatisfied="
                            + AcAcceptanceStates.gateSatisfied(state) + "）；counts=" + summary.counts());
        }
    }

    // ---------------------------------------------------------------- D11

    @Test
    @DisplayName("D11 口径一致：C+D+E+F == Σ(每个已入迭代故事已验收数)，且 E+F>0 时严格小于它")
    void acceptedCountDiffersFromGateSatisfiedWhenPriorAcceptExists() {
        Requirement requirement = requirement("d11");
        acInState(requirement, "C_ACCEPTED_WITH_BASIS", "c");
        acInState(requirement, "D_ACCEPTED_EXEMPT", "d");
        acInState(requirement, "E_ACCEPTED_GATE_OFF", "e");
        acInState(requirement, "F_ACCEPTED_BEFORE_MECHANISM", "f");

        AcceptanceSummary summary = queryService.summary(requirement.getId());
        long cd = summary.counts().get("C_ACCEPTED_WITH_BASIS")
                + summary.counts().get("D_ACCEPTED_EXEMPT");
        long cdef = cd + summary.counts().get("E_ACCEPTED_GATE_OFF")
                + summary.counts().get("F_ACCEPTED_BEFORE_MECHANISM");

        // ① 已验收总数（不论当时开没开）== 按故事逐个数的和
        long perStoryAccepted = userStoryRepository.findByRequirementId(requirement.getId()).stream()
                .filter(story -> story.getSprintId() != null)
                .mapToLong(story -> acRepository.findByUserStoryIdOrderByCodeAsc(story.getId()).stream()
                        .filter(ac -> ac.getAcceptedBy() != null).count())
                .sum();
        assertEquals(perStoryAccepted, cdef,
                "C+D+E+F 必须等于「逐故事已验收数之和」——这是与 SprintService.acAccepted 同一个口径。"
                        + "⚠ 不许改成需求级求和：acAccepted 是单个故事的数，需求级求和必然偏小");

        // ② 满足门禁的数就是 C+D
        assertEquals(cd, summary.total() - summary.blocking().size(),
                "满足门禁的 AC 数必须是 C+D（blocking 的补集）");

        // ③ 有 E/F 时，满足门禁的数必须严格小于已验收数（两个数本来就该不同）
        assertTrue(summary.counts().get("E_ACCEPTED_GATE_OFF")
                        + summary.counts().get("F_ACCEPTED_BEFORE_MECHANISM") > 0,
                "本用例必须构造出 E+F>0，否则第三条规定不了任何事");
        assertTrue(cd < perStoryAccepted,
                "E/F 存在时「满足门禁」必须严格小于「已验收」：把 E/F 塞进满足集合就等于门禁开启当天历史全通过");
    }

    // ---------------------------------------------------------------- D18 / D21

    @Test
    @DisplayName("D18 双视图：对外合并 blockingByPriorAccept，对内 counts 里 E/F 分开")
    void priorAcceptIsMergedForUsersButSplitInternally() {
        Requirement requirement = requirement("d18");
        acInState(requirement, "E_ACCEPTED_GATE_OFF", "e");
        acInState(requirement, "F_ACCEPTED_BEFORE_MECHANISM", "f");

        AcceptanceSummary summary = queryService.summary(requirement.getId());

        assertEquals(1L, summary.counts().get("E_ACCEPTED_GATE_OFF"), "E 与 F 必须在 counts 里分开");
        assertEquals(1L, summary.counts().get("F_ACCEPTED_BEFORE_MECHANISM"));
        assertEquals(2, summary.blockingByPriorAccept(),
                "对外只给一个合并的数（用户要做的事相同：重新验收）");
        assertEquals(summary.counts().get("E_ACCEPTED_GATE_OFF")
                        + summary.counts().get("F_ACCEPTED_BEFORE_MECHANISM"),
                (long) summary.blockingByPriorAccept(), "合并数必须恒等于 E+F");

        // D21：blocking 里逐条带 stateLabel，且 E/F 的标签不同（服务端下发整句，前端零字面量）
        List<String> labels = summary.blocking().stream().map(BlockingAc::stateLabel).toList();
        assertTrue(labels.contains(AcAcceptanceState.E_ACCEPTED_GATE_OFF.getLabel()),
                "blocking 必须带 E 态的中文标签：" + labels);
        assertTrue(labels.contains(AcAcceptanceState.F_ACCEPTED_BEFORE_MECHANISM.getLabel()),
                "blocking 必须带 F 态的中文标签：" + labels);
        assertNotEquals(AcAcceptanceState.E_ACCEPTED_GATE_OFF.getLabel(),
                AcAcceptanceState.F_ACCEPTED_BEFORE_MECHANISM.getLabel(),
                "『知道当时没开』与『不知道当时开没开』是两种事实，标签不能一样");
    }

    @Test
    @DisplayName("D21b 未入迭代的故事：hasAcceptEntry=false 且计入 blockingByNoSprint")
    void storyWithoutSprintHasNoAcceptEntry() {
        Requirement requirement = requirement("no-sprint");
        UserStory story = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "no-sprint");
        AcceptanceFixture.ac(acRepository, story.getId(), "no-sprint", AcStatus.NOT_CLARIFIED, null);

        AcceptanceSummary summary = queryService.summary(requirement.getId());
        assertEquals(1, summary.blockingByNoSprint());
        assertFalse(summary.blocking().get(0).hasAcceptEntry(),
                "未入迭代 → 界面上没有验收入口（PRD §5.3 已登记的产品耦合，本轮不修，只计数+指路）");
        assertNull(summary.blocking().get(0).sprintId());

        BusinessException e = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, null));
        assertTrue(lineStartingWith(e.getMessage(), "③").contains("未入迭代 1 条"),
                "③ 的第四组计数必须指出未入迭代的条数：" + e.getMessage());
        assertTrue(lineStartingWith(e.getMessage(), "④").contains("迭代管理"),
                "④ 必须指路到「迭代管理」（这类 AC 在需求详情里根本没有入口）：" + e.getMessage());
    }

    // ---------------------------------------------------------------- D25（③ 行的四组必须互斥）

    @Test
    @DisplayName("D25 ③ 四组是互斥划分：一条 A 态 AC 同时满足「未澄清」与「未入迭代」时只能记一次")
    void gateMessageGroupsAreMutuallyExclusive() {
        Requirement requirement = requirement("partition");
        // 关键：故事**不入迭代**（sprintId=null）+ AC 是 A 态 → 这一条同时满足两个标签。
        // 旧实现把 counts[A] 与 blockingByNoSprint 直接相加，同一条 AC 被数了两遍
        // （这里 blocking=1、四组之和=2；隔离实例里是 21 → 42）。
        // ★ 为什么这条缺陷能活到今天：D4~D6 用 acInState() 造的 AC 全挂在 sprintStory 上（都入迭代），
        //   于是「未入迭代」恒为 0，两套口径永不重叠 —— 测试永远是绿的。
        UserStory story = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "partition");
        AcceptanceFixture.ac(acRepository, story.getId(), "partition", AcStatus.NOT_CLARIFIED, null);

        AcceptanceSummary summary = queryService.summary(requirement.getId());
        assertEquals(1, summary.blocking().size(), "前置：本需求恰好 1 条阻断");
        assertEquals(1L, summary.counts().get(AcAcceptanceState.A_NOT_CLARIFIED.name()),
                "前置：六态计数里它确实是 A（六态计数按状态算，不看入没入迭代，口径不动）");

        BusinessException e = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认"));
        assertEquals(409, e.getCode());
        String line3 = lineStartingWith(e.getMessage(), "③");

        int total = groupTotalOf(line3);
        int[] groups = groupCountsOf(line3);
        assertEquals(total, groups[0] + groups[1] + groups[2] + groups[3],
                "③ 的四组是一个划分（partition），不是可叠加的标签：合计 " + total
                        + " 条，四组之和却是 未澄清/已澄清未验收/需重新验收/未入迭代 = "
                        + java.util.Arrays.toString(groups)
                        + "（差 " + (groups[0] + groups[1] + groups[2] + groups[3] - total)
                        + " 条 —— 同一批 AC 被数了两遍）。原行：" + line3);

        // 归属：PRD §4.6 第 4 条 —— 同时属于「故事未入迭代」的，先按第④类处理（先入迭代）
        assertEquals(1, groups[3], "必须整条记进「未入迭代」：" + line3);
        assertEquals(0, groups[0], "已记入「未入迭代」的 A 态不得再记进「未澄清」：" + line3);
        assertEquals(0, groups[1], "B 组必须为 0：" + line3);
        assertEquals(0, groups[2], "需重新验收必须为 0：" + line3);
    }

    @Test
    @DisplayName("D25b 需重新验收组同样先扣未入迭代：E 态 AC 挂在未入迭代故事上只记「未入迭代」")
    void priorAcceptGroupAlsoExcludesStoriesWithoutSprint() {
        Requirement requirement = requirement("partition-prior");
        // E 态（关闭期验收）= ② 的「需重新验收」来源，但它的故事没入迭代 → 没有验收入口，
        // 按 PRD §4.6 第 4 条必须先归「未入迭代」，不能同时算进「需重新验收」。
        UserStory story = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "partition-prior");
        AcceptanceCriteria e = AcceptanceFixture.ac(acRepository, story.getId(), "partition-prior",
                AcStatus.CLARIFIED, operatorId);
        writeAcceptanceDirectly(e.getId(), AcceptGateState.GATE_OFF, 1);

        AcceptanceSummary summary = queryService.summary(requirement.getId());
        assertEquals(1, summary.blockingByPriorAccept(), "前置：② 口径下它有 1 条需重新验收（不看入口）");
        assertEquals(1, summary.blockingByNoSprint(), "前置：它确实没有验收入口");

        BusinessException error = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认"));
        String line3 = lineStartingWith(error.getMessage(), "③");

        int total = groupTotalOf(line3);
        int[] groups = groupCountsOf(line3);
        assertEquals(total, groups[0] + groups[1] + groups[2] + groups[3],
                "③ 四组之和必须等于合计（E 态未入迭代时也不能被数两遍）：" + line3);
        assertEquals(1, groups[3], "必须记进「未入迭代」：" + line3);
        assertEquals(0, groups[2],
                "同一批 AC 不得同时记进「需重新验收」——否则用户会以为既要先入迭代又要重新验收：" + line3);
    }

    /**
     * 【D26】② 与 ③ 必须是**同一个数**。
     *
     * <p><b>缺陷</b>：② 用 {@code summary.blockingByPriorAccept()}（= counts[E] + counts[F]，<b>不看入口</b>），
     * ③ 用 {@code groups.priorAccept()}（= 已入迭代的 E/F + <b>已入迭代的 INCONSISTENT</b>）。两者只要
     * 存在「E/F 且故事未入迭代」或「已入迭代的 INCONSISTENT」就不相等，而两句话里都叫「需重新验收」。
     * 用户在一段拒绝文案里看到两个对不上的数字，不知道该信哪个。</p>
     *
     * <p><b>本夹具为什么恰好构出两个方向</b>：一条 E 挂在未入迭代故事上（② 比 ③ 多 1），
     * 一条 INCONSISTENT 挂在已入迭代故事上（③ 比 ② 多 1）——<b>两处偏差方向相反、数值相等</b>，
     * 所以在旧实现下 ② = ③ 也会相等，这条<b>可能抓不到缺陷</b>。它是 chief 给的形状，
     * 我保留它作为「同一场景下的口径一致性」证据，但真正守缺陷的是 D26b / D26c（方向单一）。</p>
     */
    @Test
    @DisplayName("D26 ② 的「需重新验收」与 ③ 的「需重新验收」必须是同一个数")
    void line2AndLine3AgreeOnPriorAcceptCount() {
        Requirement requirement = requirement("line2-line3");

        // 2 条 E 态：1 条入迭代、1 条未入迭代
        UserStory sprintStoryA = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                SPRINT_ID, "l23-a");
        AcceptanceCriteria eInSprint = AcceptanceFixture.ac(acRepository, sprintStoryA.getId(), "l23-a",
                AcStatus.CLARIFIED, operatorId);
        writeAcceptanceDirectly(eInSprint.getId(), AcceptGateState.GATE_OFF, 1);

        UserStory backlogStoryB = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "l23-b");
        AcceptanceCriteria eNoSprint = AcceptanceFixture.ac(acRepository, backlogStoryB.getId(), "l23-b",
                AcStatus.CLARIFIED, operatorId);
        writeAcceptanceDirectly(eNoSprint.getId(), AcceptGateState.GATE_OFF, 1);

        // 1 条 INCONSISTENT，且**入迭代**（有验收入口）
        UserStory sprintStoryC = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                SPRINT_ID, "l23-c");
        AcceptanceCriteria inconsistent = AcceptanceFixture.ac(acRepository, sprintStoryC.getId(), "l23-c",
                AcStatus.CLARIFIED, operatorId);
        writeAcceptanceDirectly(inconsistent.getId(), AcceptGateState.GATE_ON, 1);

        AcceptanceSummary summary = queryService.summary(requirement.getId());
        assertEquals(3, summary.blocking().size(), "前置：三条都阻断");

        BusinessException error = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认"));
        String message = error.getMessage();
        String line2 = lineStartingWith(message, "②");
        String line3 = lineStartingWith(message, "③");

        int line2Count = countOfReacceptInLine2(line2);
        int line3Count = groupCountsOf(line3)[2];
        assertEquals(line2Count, line3Count,
                "② 与 ③ 都写着「需重新验收」，数字必须相等：②=" + line2Count
                        + "、③=" + line3Count + "。② 原行：" + line2 + "；③ 原行：" + line3);
    }

    /**
     * 【D26b】只偏移一个方向：1 条 E 入迭代 + 1 条 E 未入迭代 → ② 必须等于 ③。
     *
     * <p>这条<b>在旧实现下必然红</b>：② 数 counts[E]=2，③ 只数已入迭代的 E=1。
     * 没有 INCONSISTENT 参与，所以不存在「两个偏差相抵」。</p>
     */
    @Test
    @DisplayName("D26b E 未入迭代时 ② 与 ③ 仍须同数（单方向偏移，不被 INCONSISTENT 抵消）")
    void priorAcceptMismatchFromBacklogStoryIsVisible() {
        Requirement requirement = requirement("line2-line3-e");

        UserStory sprintStory = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                SPRINT_ID, "l23e-in");
        AcceptanceCriteria eInSprint = AcceptanceFixture.ac(acRepository, sprintStory.getId(), "l23e-in",
                AcStatus.CLARIFIED, operatorId);
        writeAcceptanceDirectly(eInSprint.getId(), AcceptGateState.GATE_OFF, 1);

        UserStory backlogStory = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "l23e-out");
        AcceptanceCriteria eNoSprint = AcceptanceFixture.ac(acRepository, backlogStory.getId(), "l23e-out",
                AcStatus.CLARIFIED, operatorId);
        writeAcceptanceDirectly(eNoSprint.getId(), AcceptGateState.GATE_OFF, 1);

        AcceptanceSummary summary = queryService.summary(requirement.getId());
        assertEquals(2, summary.blocking().size());
        assertEquals(2, summary.blockingByPriorAccept(), "前置：按状态有 2 条 E");

        BusinessException error = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认"));
        String message = error.getMessage();
        String line2 = lineStartingWith(message, "②");
        String line3 = lineStartingWith(message, "③");

        int line2Count = countOfReacceptInLine2(line2);
        int line3Count = groupCountsOf(line3)[2];
        assertEquals(line2Count, line3Count,
                "② 数了 2 条 E（不看入口）、③ 只数已入迭代的 1 条——同叫「需重新验收」却不同数。"
                        + "②=" + line2Count + "、③=" + line3Count + "。② 原行：" + line2 + "；③ 原行：" + line3);
    }

    /**
     * 【D26c】只偏移另一个方向：1 条已入迭代的 INCONSISTENT → ③ 不许把它算成「需重新验收」。
     *
     * <p>PRD {@code v1.5-...PRD.md:243}：护栏态「<b>不参与</b>六态计数，作用只是让提示更准」。
     * 把它塞进「需重新验收」恰恰是让它参与了计数；它的处置是「先查为什么数据坏了」，
     * 不是「再验一遍」。所以正解是 ③ 只数 E/F，差额单独用一句话说出来。</p>
     *
     * <p>这条在旧实现下也<b>必然红</b>：③ 会数成 1，而 ② 是 0。</p>
     */
    @Test
    @DisplayName("D26c 已入迭代的 INCONSISTENT 不得算进「需重新验收」，须单独说「数据异常」")
    void inconsistentIsNotCountedAsReaccept() {
        Requirement requirement = requirement("line2-line3-inconsistent");
        UserStory sprintStory = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                SPRINT_ID, "l23c-in");
        AcceptanceCriteria ac = AcceptanceFixture.ac(acRepository, sprintStory.getId(), "l23c-in",
                AcStatus.CLARIFIED, operatorId);
        writeAcceptanceDirectly(ac.getId(), AcceptGateState.GATE_ON, 1);

        AcceptanceSummary summary = queryService.summary(requirement.getId());
        assertEquals(1L, summary.counts().get(AcAcceptanceState.INCONSISTENT.name()), "前置：它确实是护栏态");
        assertEquals(0, summary.blockingByPriorAccept(), "前置：② 口径下它不是 E/F");

        BusinessException error = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认"));
        String message = error.getMessage();
        String line2 = lineStartingWith(message, "②");
        String line3 = lineStartingWith(message, "③");

        assertEquals(0, groupCountsOf(line3)[2],
                "数据异常不是「需重新验收」：它的处置是先查数据为什么坏。③ 原行：" + line3);
        assertEquals(countOfReacceptInLine2(line2), groupCountsOf(line3)[2],
                "② 与 ③ 仍须同数。② 原行：" + line2 + "；③ 原行：" + line3);
        assertTrue(line3.contains("数据异常"),
                "差额不能静默消失：③ 后面必须补一句「另有 N 条数据状态异常，需人工核查」。③ 原行：" + line3);
    }

    /**
     * 【D26d】既自相矛盾、又没验收入口的行，必须归「数据异常」而不是「未入迭代」，
     * 且<b>与前端同一优先级</b>（前端 {@code buildGroups} 也是 INCONSISTENT 在 NO_ENTRY 之前）。
     *
     * <p>如果后端先按「没入口」收、前端先按「数据异常」收，同一批数据两边数字就对不上——
     * 一个说「未入迭代 1 条」、另一个画在「数据异常」组里。</p>
     *
     * <p>PRD §4.6 第 4 条只说「未入迭代优先于状态组」，没说它优先于护栏态；
     * 而护栏态的定义是「不参与计数、只让提示更准」（v1.5:243），所以它连「未入迭代」也不进。</p>
     */
    @Test
    @DisplayName("D26d INCONSISTENT 与无入口同时成立时归「数据异常」（与前端同一优先级）")
    void inconsistentWinsOverNoEntry() {
        Requirement requirement = requirement("line2-inconsistent-noentry");
        // 未入迭代的故事 + 护栏态 AC：两个标签同时成立
        UserStory backlog = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "i-noentry");
        AcceptanceCriteria ac = AcceptanceFixture.ac(acRepository, backlog.getId(), "i-noentry",
                AcStatus.CLARIFIED, operatorId);
        writeAcceptanceDirectly(ac.getId(), AcceptGateState.GATE_ON, 1);

        AcceptanceSummary summary = queryService.summary(requirement.getId());
        assertEquals(1L, summary.counts().get(AcAcceptanceState.INCONSISTENT.name()), "前置：确实是护栏态");
        assertFalse(summary.blocking().get(0).hasAcceptEntry(), "前置：确实没有验收入口");

        BusinessException error = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认"));
        String line3 = lineStartingWith(error.getMessage(), "③");

        int[] groups = groupCountsOf(line3);
        assertEquals(0, groups[3],
                "它不能被算进「未入迭代」——否则前端画在「数据异常」组、后端数进第④组，两边数字对不上。"
                        + "③ 原行：" + line3);
        assertTrue(line3.contains(AcAcceptanceState.INCONSISTENT.getLabel()),
                "必须由补语点明它是「" + AcAcceptanceState.INCONSISTENT.getLabel() + "」。③ 原行：" + line3);
    }

    /**
     * 【D26e】Chief 场景 1 的精确形状：**只有 1 条 E 态、且它所属故事未入迭代**。
     *
     * <p>旧口径下 ② 数 {@code blockingByPriorAccept}（不看入口）= 1，③ 数已入迭代的 E/F = 0，
     * 同一段拒绝文案里「需重新验收」出现 1 和 0 两个数。</p>
     *
     * <p>为什么它和 D26b 不能互相替代：D26b 是「1 条入迭代 + 1 条未入迭代」，
     * ③ 的结果是 1 而不是 0——只要实现把「未入迭代优先」写反成「状态优先」，两边仍然可能撞对。
     * 只有「③ 必须是 0」这一个边界，才能把「缺口彻底归零」和「少算了一条」分开。</p>
     */
    @Test
    @DisplayName("D26e 只剩 1 条 E 且它未入迭代时，② 与 ③ 都必须为 0（场景1 精确形状）")
    void onlyBacklogPriorAcceptMeansNothingToReaccept() {
        Requirement requirement = requirement("line2-line3-e-only-backlog");
        UserStory backlogStory = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "l23e-only");
        AcceptanceCriteria eNoSprint = AcceptanceFixture.ac(acRepository, backlogStory.getId(), "l23e-only",
                AcStatus.CLARIFIED, operatorId);
        writeAcceptanceDirectly(eNoSprint.getId(), AcceptGateState.GATE_OFF, 1);

        AcceptanceSummary summary = queryService.summary(requirement.getId());
        assertEquals(1, summary.blocking().size(), "前置：只有这一条阻断");
        assertEquals(1, summary.blockingByPriorAccept(), "前置：按状态口径它确实是 1 条 E");

        BusinessException error = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认"));
        String message = error.getMessage();
        String line2 = lineStartingWith(message, "②");
        String line3 = lineStartingWith(message, "③");

        assertEquals(0, countOfReacceptInLine2(line2),
                "它没有验收入口，无从「重新验收」——② 不许说 1 条。② 原行：" + line2);
        assertEquals(0, groupCountsOf(line3)[2],
                "③ 的「需重新验收」也必须是 0。③ 原行：" + line3);
        assertEquals(1, groupCountsOf(line3)[3],
                "它必须落在「未入迭代」组，否则这条 AC 从四组里凭空消失。③ 原行：" + line3);
        assertEquals(countOfReacceptInLine2(line2), groupCountsOf(line3)[2],
                "② 与 ③ 仍须同数。② 原行：" + line2 + "；③ 原行：" + line3);
    }

    /** 从 ② 行取「其中 N 条是在本核验启用之前完成的验收」。 */
    private static int countOfReacceptInLine2(String line2) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("其中 (\\d+) 条是在本核验启用之前完成的验收").matcher(line2);
        assertTrue(m.find(), "② 行必须含「其中 N 条是在本核验启用之前完成的验收」：" + line2);
        return Integer.parseInt(m.group(1));
    }

    /** 取 ③ 行的「未满足合计 N 条」。 */    private static int groupTotalOf(String line3) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("未满足合计 (\\d+) 条").matcher(line3);
        assertTrue(m.find(), "③ 行必须含「未满足合计 N 条」：" + line3);
        return Integer.parseInt(m.group(1));
    }

    /**
     * 从 ③ 行的**文案本身**取四组计数（顺序与文案一致：未澄清 / 已澄清未验收 / 需重新验收 / 未入迭代）。
     *
     * <p>不回头读 {@code summary}：断言的对象必须是用户看到的那句话，
     * 否则解析逻辑与实现共用同一个来源，写错了也解析得出来。</p>
     */
    private static int[] groupCountsOf(String line3) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "未澄清 (\\d+) 条、已澄清未验收 (\\d+) 条、需重新验收 (\\d+) 条、未入迭代 (\\d+) 条")
                .matcher(line3);
        assertTrue(m.find(), "③ 行必须含四组计数（顺序与文案一致）：" + line3);
        return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4))};
    }

    @Test
    @DisplayName("D22 关掉之后没有 AC 查询：关闭态汇总端点 404 由 AcceptanceBasesDisabledApiTest 覆盖")
    void summaryCountsAlwaysContainSevenStates() {
        Requirement requirement = requirement("seven");
        acInState(requirement, "C_ACCEPTED_WITH_BASIS", "c");
        AcceptanceSummary summary = queryService.summary(requirement.getId());
        assertEquals(7, summary.counts().size(), "七键必须齐全：缺键会让前端某一态消失而不是显示 0");
        assertEquals(summary.total(), countOf(summary).values().stream().mapToLong(Long::longValue).sum(),
                "七态计数之和必须等于 AC 总数");
    }
}
