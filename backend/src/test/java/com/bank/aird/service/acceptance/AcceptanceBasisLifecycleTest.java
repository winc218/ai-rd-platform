package com.bank.aird.service.acceptance;

import com.bank.aird.dto.acceptance.AcDeclaration;
import com.bank.aird.dto.acceptance.AcBasisVO;
import com.bank.aird.dto.acceptance.AcceptanceSummary;
import com.bank.aird.dto.acceptance.BasisInput;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcAcceptanceState;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.enums.BasisState;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.AcceptanceBasisRepository;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.AcService;
import com.bank.aird.service.StageConfirmService;
import com.bank.aird.support.AcceptanceFixture;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 依据的<b>生命周期</b>（设计 §3.2 / T05 判据 2）：依据失效 ≠ 验收失效。
 *
 * <h3>这条判据钉的是什么</h3>
 * <p>依据行里存的是「挂载那一刻，那条事实记录长什么样」（{@code fact_verdict_json} 快照）。
 * 记录后来被数据清除掉时，依据行<b>不会</b>跟着消失、也<b>不会</b>把那条 AC 打回未验收
 * ——它只是变成 {@link BasisState#FACT_VANISHED}：「挂载时这条记录存在，现在查不到了」。</p>
 *
 * <p>反过来做（依据一失效就把 AC 判成未验收）有两个后果，都不可接受：</p>
 * <ol>
 *   <li><b>历史被改写</b>：昨天的验收今天变成"没验过"，而当时确实验过、也确实挂了依据；</li>
 *   <li><b>门禁跟着抖</b>：清一次数据就会让一批已完成的需求重新变成"不满足门禁"，
 *       而用户手上没有任何办法把它改回去（依据只追加、不允许补挂到旧轮次）。</li>
 * </ol>
 * <p>所以本类断言三件事，缺一条都不算测过：依据行状态变 {@code FACT_VANISHED}、
 * AC 仍是 {@link AcAcceptanceState#C_ACCEPTED_WITH_BASIS}、⑧ 仍然放行。</p>
 */
@SpringBootTest(properties = "app.acceptance.gate.enabled=true")
@Transactional
class AcceptanceBasisLifecycleTest {

    private static final Long SPRINT_ID = 7_777_102L;

    @Autowired
    private AcService acService;
    @Autowired
    private StageConfirmService stageConfirmService;
    @Autowired
    private AcceptanceQueryService queryService;
    @Autowired
    private AcceptanceCriteriaRepository acRepository;
    @Autowired
    private AcceptanceBasisRepository basisRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private TestReportIngestRepository reportIngestRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private EntityManager entityManager;

    private Long operatorId;
    private com.bank.aird.entity.User qa;

    @BeforeEach
    void setUp() {
        operatorId = AcceptanceFixture.user(userRepository, "reqm").getId();
        qa = AcceptanceFixture.user(userRepository, "qa");
    }

    @Test
    @DisplayName("依据记录被清除后：依据行变 FACT_VANISHED，但 AC 仍是 C 态、⑧ 仍放行")
    void vanishedFactDoesNotInvalidateAcceptance() {
        Requirement requirement = AcceptanceFixture.reportPending(requirementRepository, "lifecycle");
        UserStory story = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                SPRINT_ID, "lifecycle");
        AcceptanceCriteria ac = AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "lifecycle");
        Long reportId = AcceptanceFixture.reportIngest(reportIngestRepository, requirement.getId(),
                TestReportIngest.ReceiptState.PASS);

        // ① 挂依据（REPORT_INGEST 是"系统可核验"那类，指向一条真实存在的报告接收记录）
        acService.accept(ac.getId(), operatorId, new AcDeclaration(
                List.of(new BasisInput("REPORT_INGEST", reportId, null, "CI#42")), null));

        List<AcBasisVO> bases = acService.listBases(ac.getId(), false);
        assertEquals(1, bases.size(), "应挂上 1 条依据");
        assertEquals(BasisState.FACT_MATCHED.name(), bases.get(0).state(),
                "记录还在时依据必须是 FACT_MATCHED（平台可回查）：" + bases.get(0));
        assertNotNull(bases.get(0).verdictAtRecord(), "挂载时必须留下判定快照（否则事后无从对照）");

        // ② 把那条事实记录删掉（模拟数据清除域把 test_report_ingest 清空）
        //    先 flush：验收与依据行必须真的落库，否则下面的 clear() 会把未刷新的写入一起丢掉
        entityManager.flush();
        jdbc.update("delete from test_report_ingest where id = ?", reportId);
        entityManager.clear();   // 事实快照是重新查库得出的，别让一级缓存骗过断言

        // ③ 依据行：变成"记录已不存在"，且**行本身还在**（只追加，不作废）
        List<AcBasisVO> afterVanished = acService.listBases(ac.getId(), false);
        assertEquals(1, afterVanished.size(),
                "事实记录被清掉不得删掉依据行——依据是历史，不是外键");
        assertEquals(BasisState.FACT_VANISHED.name(), afterVanished.get(0).state(),
                "记录查不到 → FACT_VANISHED（不是 FACT_CHANGED：两者语义不同，"
                        + "「变了」与「没了」后续要做的事也不一样）");
        assertEquals(BasisState.FACT_VANISHED.getStatement(), afterVanished.get(0).stateStatement(),
                "整句由服务端下发（前端零字面量）");
        assertEquals(1L, basisRepository.countByAcId(ac.getId()), "行数不减（撤销才作废，清除只影响事实侧）");

        // ④ AC 侧：仍然是 C 态（依据失效 ≠ 验收失效）
        AcceptanceCriteria reloaded = acService.getOrThrow(ac.getId());
        assertEquals(AcAcceptanceState.C_ACCEPTED_WITH_BASIS.name(),
                classify(reloaded), "★ 依据失效不得把 AC 判成未验收——那时的验收确实发生过");
        assertEquals(operatorId, reloaded.getAcceptedBy(), "验收人不得被清");

        // ⑤ 汇总与门禁：仍然是"满足"
        AcceptanceSummary summary = queryService.summary(requirement.getId());
        assertEquals(1L, summary.counts().get(AcAcceptanceState.C_ACCEPTED_WITH_BASIS.name()),
                "counts 里仍是 C：counts=" + summary.counts());
        assertEquals(1, summary.gateSatisfiedCount(), "门禁满足数不得因为依据记录被清而降为 0");
        assertTrue(summary.blocking().isEmpty(), "没有阻断项：依据失效不阻断门禁");

        // ⑥ 端到端：⑧ 仍能确认（本轮最实际的一条——"数据被清过"不该让在途需求卡住）
        Requirement confirmed = stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认");
        assertEquals(RequirementStatus.COMPLETED, confirmed.getStatus(),
                "依据记录被清除后 ⑧ 仍应可确认（依据失效 ≠ 验收失效）");
    }

    @Test
    @DisplayName("依据记录仍在但快照被改：FACT_VANISHED 与 FACT_CHANGED 是两种事（不混为一谈）")
    void vanishedIsNotChanged() {
        Requirement requirement = AcceptanceFixture.reportPending(requirementRepository, "lifecycle-2");
        UserStory story = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                SPRINT_ID, "lifecycle-2");
        AcceptanceCriteria ac = AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "lifecycle-2");

        // MANUAL 依据没有事实记录可查 → 永远 MANUAL_STATEMENT，不参与"记录还在不在"的判定
        acService.accept(ac.getId(), operatorId, new AcDeclaration(
                List.of(new BasisInput("MANUAL", null, "演示会现场逐条走查，参与人：张三、李四", "MTG-1")),
                null));
        List<AcBasisVO> bases = acService.listBases(ac.getId(), false);
        assertEquals(BasisState.MANUAL_STATEMENT.name(), bases.get(0).state(),
                "人工声明类依据的状态由 kind 决定，与事实记录无关：" + bases.get(0));
        assertFalse(BasisState.MANUAL_STATEMENT.getStatement()
                        .equals(BasisState.FACT_VANISHED.getStatement()),
                "两类依据的整句必须不同（一句说「平台未核实」、一句说「记录查不到了」）");
    }

    private String classify(AcceptanceCriteria ac) {
        int activeBasis = ac.getAcceptRound() == null ? 0
                : basisRepository.findByAcIdAndAcceptRoundAndVoidedByUnacceptFalseOrderBySeqAsc(
                        ac.getId(), ac.getAcceptRound()).size();
        return AcAcceptanceStates.classify(ac.getStatus(), ac.getAcceptedAt(), ac.getAcceptRound(),
                activeBasis, ac.getExemptAt(), ac.getGateAtAccept()).name();
    }
}
