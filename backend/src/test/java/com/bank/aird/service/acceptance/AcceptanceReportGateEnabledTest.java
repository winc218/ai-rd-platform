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
