package com.bank.aird.service.acceptance;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.acceptance.AcceptanceSummary;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcceptGateState;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageApprovalRepository;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * ⑧ 门禁<b>关闭态</b>（设计 §9 T-D 的 D1、D2、D1b）。默认配置（{@code gate.enabled=false}）。
 *
 * <h3>关闭态的承诺</h3>
 * <p>「关掉就是老系统」：⑧ 确认照旧成功、不读 AC、不数 AC；唯一新增的是同一条审批行上
 * 两列的写入（{@code GATE_OFF} + 快照 <b>SQL NULL</b>）。</p>
 *
 * <p><b>为什么 D1b 必须是"造 E/F 数据"而不是"断言没查库"</b>：断言"没查库"要 mock/计数器，
 * 那是在测实现；而关闭期的承诺是"AC 是什么状态都不影响 ⑧ 确认"——造出 E/F（开启态下必然阻断），
 * 确认仍然成功，语义才被钉住。</p>
 */
@SpringBootTest
@Transactional
class AcceptanceReportGateTest {

    private static final Long SPRINT_ID = 7_777_002L;

    @Autowired
    private StageConfirmService stageConfirmService;
    @Autowired
    private AcceptanceQueryService queryService;
    @Autowired
    private AcService acService;
    @Autowired
    private AcceptanceCriteriaRepository acRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private StageApprovalRepository approvalRepository;
    @Autowired
    private JdbcTemplate jdbc;

    private com.bank.aird.entity.User qa;
    private com.bank.aird.entity.User reqm;

    @BeforeEach
    void setUp() {
        qa = AcceptanceFixture.user(userRepository, "qa");
        reqm = AcceptanceFixture.user(userRepository, "reqm");
    }

    @Test
    @DisplayName("D1 关闭态 ⑧ 确认成功 → COMPLETED（AC 状态不参与判定）")
    void closedGateConfirmCompletes() {
        Requirement requirement = AcceptanceFixture.reportPending(requirementRepository, "closed");
        // 造一条 A 态 AC：开启态下必然阻断
        UserStory story = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                SPRINT_ID, "closed");
        AcceptanceFixture.ac(acRepository, story.getId(), "closed", AcStatus.NOT_CLARIFIED, null);

        Requirement saved = stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认");
        assertEquals(RequirementStatus.COMPLETED, saved.getStatus(),
                "关闭态必须与升级前一致：⑧ 确认直接完成，不看 AC");
    }

    @Test
    @DisplayName("D2 ⑧ 审批行写 GATE_OFF 且快照列为 SQL NULL；其它阶段两列为 null")
    void closedGateWritesGateOffAndNullSnapshot() {
        Requirement requirement = AcceptanceFixture.reportPending(requirementRepository, "closed-mark");
        stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认");

        StageApproval approval = approvalRepository
                .findTopByRequirementIdAndStageAndActionOrderByOperateTimeDescIdDesc(
                        requirement.getId(), "TEST_REPORT", StageAction.APPROVE)
                .orElseThrow(() -> new AssertionError("缺少 ⑧ 审批留痕"));
        assertEquals("GATE_OFF", approval.getAcceptanceGateResult(),
                "关闭态也要写标记：否则「门禁从关到开」那一刻只能靠猜");

        // ★ 必须是 SQL NULL，不是 ""、不是 {}、不是 0：
        //   0 会被读成"统计了，0 条未满足"（那是开启态语义）；{} 会被读成"统计执行了但为空"。
        String snapshot = jdbc.queryForObject(
                "select acceptance_gate_snapshot_json from stage_approval "
                        + "where requirement_id = ? and stage = 'TEST_REPORT' and action = 'APPROVE'",
                String.class, requirement.getId());
        assertNull(snapshot, "GATE_OFF 时快照列必须是 SQL NULL，实际：" + snapshot);

        // 其它阶段的两列必须为 null（①③④ 的确认不属于 ⑧ 门禁）
        Requirement reviewRequirement = seededRequirement(RequirementStatus.PENDING_REVIEW);
        stageConfirmService.confirm(reviewRequirement.getId(), "REQ_REVIEW", reqm, "同意");
        StageApproval reviewApproval = approvalRepository
                .findTopByRequirementIdAndStageAndActionOrderByOperateTimeDescIdDesc(
                        reviewRequirement.getId(), "REQUIREMENT_REVIEW", StageAction.APPROVE)
                .orElseThrow(() -> new AssertionError("缺少 ① 审批留痕"));
        assertNull(reviewApproval.getAcceptanceGateResult(), "① 的确认不得带门禁结论");
        assertNull(reviewApproval.getAcceptanceGateSnapshotJson(), "① 的确认不得带门禁快照");
    }

    @Test
    @DisplayName("D1b 关闭态造 E/F 数据（开启必然阻断）→ ⑧ 确认仍必须成功")
    void closedGateIgnoresPriorAcceptStates() {
        Requirement requirement = AcceptanceFixture.reportPending(requirementRepository, "closed-prior");
        UserStory storyE = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                SPRINT_ID, "e");
        AcceptanceCriteria acE = AcceptanceFixture.clarifiedAc(acRepository, storyE.getId(), "e");
        UserStory storyF = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                SPRINT_ID, "f");
        AcceptanceCriteria acF = AcceptanceFixture.clarifiedAc(acRepository, storyF.getId(), "f");

        // E：关闭期完成的验收（GATE_OFF）
        acE.setAcceptedBy(reqm.getId());
        acE.setAcceptedAt(Instant.now());
        acE.setAcceptRound(1);
        acE.setGateAtAccept(AcceptGateState.GATE_OFF);
        acRepository.save(acE);
        // F：机制启用前的验收（无标记、无轮次）
        acF.setAcceptedBy(reqm.getId());
        acF.setAcceptedAt(Instant.now());
        acRepository.save(acF);

        // 前提成立性检查：这组数据在"开启"口径下确实不满足门禁
        AcceptanceSummary summary = queryService.summary(requirement.getId());
        assertEquals(2, summary.blocking().size(),
                "前提不成立：E/F 应当出现在阻断清单里。实际 counts=" + summary.counts());

        Requirement saved = stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认");
        assertEquals(RequirementStatus.COMPLETED, saved.getStatus(),
                "关闭态不受 AC 状态影响：E/F 存在也必须能确认（这是语义断言，不是「没查库」）");
    }

    @Test
    @DisplayName("D3 关闭态：服务层只给数据不判开关（404 的口径在 Controller，HTTP 断言见 AcceptanceBasesDisabledApiTest）")
    void summaryIsPureDataWhenClosed() {
        Requirement requirement = AcceptanceFixture.reportPending(requirementRepository, "closed-404");
        AcceptanceSummary summary = queryService.summary(requirement.getId());
        assertEquals(false, summary.gateEnabled(), "关闭态汇总里的 gateEnabled 必须是 false（前端据此不渲染卡片）");
        assertEquals(0, summary.total(), "没有 AC 时 total=0，blocking 为空");
        assertEquals(0, summary.blocking().size());
        // 关闭态的 404 由 Controller 承担（见 AcceptanceBasesDisabledApiTest 的真实 HTTP 断言）：
        // 本方法刻意不去断言 404，是为了钉住「服务层不判开关」这个分工——否则内部调用方会被误伤。
        assertEquals(7, summary.counts().size(), "七键齐全，关闭态也一样（这是数据形状，不是开关行为）");
    }

    private Requirement seededRequirement(RequirementStatus status) {
        Requirement requirement = new Requirement();
        requirement.setId(AcceptanceFixture.nextId());
        requirement.setCode("REQ-ACC-SEED-" + requirement.getId());
        requirement.setTitle("门禁夹具-" + status.name());
        requirement.setStatus(status);
        requirement.setP0Unclosed(0);
        requirement.setP1Unclosed(0);
        requirement.setArchived(false);
        requirement.setCreatedAt(Instant.now());
        requirement.setUpdatedAt(Instant.now());
        return requirementRepository.save(requirement);
    }
}
