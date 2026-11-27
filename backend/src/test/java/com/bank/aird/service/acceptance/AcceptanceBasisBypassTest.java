package com.bank.aird.service.acceptance;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.acceptance.BasisInput;
import com.bank.aird.entity.AcceptanceBasis;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcAcceptanceState;
import com.bank.aird.enums.AcceptGateState;
import com.bank.aird.enums.BasisKind;
import com.bank.aird.repository.AcceptanceBasisRepository;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.AcService;
import com.bank.aird.support.AcceptanceFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>"补挂依据洗白历史验收"这个后门的两层防线</b>（lead D23a / D23b）。门禁开启上下文。
 *
 * <h3>后门是什么</h3>
 * <p>关闭期完成的验收是 E 态（不满足门禁）。若判定顺序是"先看依据、后看开关"，那么给这条 AC
 * 补挂一条依据后 {@code activeBasisCount > 0} 立刻成立 → 判成 C → {@code gateSatisfied=true}
 * → 门禁放行。一次"补挂"就把历史验收洗白了，§5.5 要求的"必须重新验收"形同虚设。</p>
 *
 * <h3>两层防线（缺一不可）</h3>
 * <ol>
 *   <li><b>写入口</b>：{@code PUT /acs/{id}/bases} 对 {@code gate_at_accept != GATE_ON} 的 AC 返回 409
 *       → {@link #d23b}；</li>
 *   <li><b>判定层</b>：{@code classify} 先按 {@code gate_at_accept} 分流，再看依据
 *       → {@link #d23a}。<b>即使有人绕过写路径直接改库</b>，E 仍是 E。</li>
 * </ol>
 *
 * <p><b>D23a 为什么要直接落库造数</b>：正常路径会被第一层防线（409）拦住，所以"E 态 + 有依据"
 * 这个组合<b>只能</b>直接构造。判据里必须写明这一点——否则下一个人为了让用例变绿，会去放宽
 * API 的 409，把第一层防线拆掉。</p>
 */
@SpringBootTest(properties = "app.acceptance.gate.enabled=true")
@Transactional
class AcceptanceBasisBypassTest {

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

    private Long operatorId;
    private AcceptanceCriteria ac;

    @BeforeEach
    void setUp() {
        operatorId = AcceptanceFixture.user(userRepository, "reqm").getId();
        Requirement requirement = AcceptanceFixture.requirement(requirementRepository, "bypass");
        UserStory story = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "bypass");
        ac = AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "bypass");
    }

    /** 把 AC 造成"关闭期完成验收"的样子（E 态）：写路径在开启态不会产出这种行。 */
    private void makeItGateOffAccepted() {
        AcceptanceCriteria entity = acService.getOrThrow(ac.getId());
        entity.setAcceptedBy(operatorId);
        entity.setAcceptedAt(Instant.now());
        entity.setAcceptRound(1);
        entity.setGateAtAccept(AcceptGateState.GATE_OFF);
        acRepository.save(entity);
    }

    /** 直接落一条有效依据（绕过 append：append 会 409）。 */
    private void insertBasisDirectly(int round, int seq, String statement) {
        AcceptanceBasis row = new AcceptanceBasis();
        row.setId(AcceptanceFixture.nextId());
        row.setAcId(ac.getId());
        row.setAcceptRound(round);
        row.setSeq(seq);
        row.setKind(BasisKind.MANUAL);
        row.setStatement(statement);
        row.setRecordedBy(operatorId);
        row.setRecordedAt(Instant.now());
        row.setVoidedByUnaccept(false);
        basisRepository.save(row);
    }

    @Test
    @DisplayName("D23a 直接落库造「GATE_OFF + 1 条有效依据」→ classify 仍是 E，gateSatisfied 为 false")
    void gateOffWithBasisStaysE() {
        makeItGateOffAccepted();
        insertBasisDirectly(1, 1, "关闭期验收之后被人为补挂的依据");

        AcceptanceCriteria reloaded = acService.getOrThrow(ac.getId());
        // 依据确实"有效"（未作废、属于当前轮）：这不是空跑
        assertEquals(1, basisRepository
                .findByAcIdAndAcceptRoundAndVoidedByUnacceptFalseOrderBySeqAsc(ac.getId(), 1).size(),
                "前提不成立：这条依据必须是「当前轮有效」，否则本用例证明不了判定顺序");

        AcAcceptanceState state = AcAcceptanceStates.classify(
                reloaded.getStatus(), reloaded.getAcceptedAt(), reloaded.getAcceptRound(),
                1, reloaded.getExemptAt(), reloaded.getGateAtAccept());
        assertEquals(AcAcceptanceState.E_ACCEPTED_GATE_OFF, state,
                "判定顺序必须是「先看开关、再看依据」：GATE_OFF 的验收即使有有效依据也仍是 E。"
                        + "改成先看依据就会把它判成 C（达标），一次补挂把历史验收洗白");
        assertFalse(AcAcceptanceStates.gateSatisfied(state), "E 永不满足门禁");

        Map<String, Object> vo = acService.toVO(reloaded);
        assertEquals("E_ACCEPTED_GATE_OFF", vo.get("acceptanceState"),
                "列表 VO 的 acceptanceState 也必须来自同一个判定（不能自己另算一套）");
        assertEquals(1, vo.get("basisCount"), "依据条数照实显示 1 条（不藏起来）");
        assertTrue(String.valueOf(vo.get("pendingReason")).contains("重新验收"),
                "E 态必须明说要重新验收；实际：" + vo.get("pendingReason"));
    }

    @Test
    @DisplayName("D23b 对 E 态 AC 调补挂（PUT /bases）→ 409，且依据表没有新增行")
    void appendBasisOnGateOffAcceptedIsConflict() {
        makeItGateOffAccepted();

        BusinessException e = assertThrows(BusinessException.class, () -> acService.appendBasis(
                ac.getId(), operatorId, List.of(new BasisInput("MANUAL", null, "试图补挂", null))));

        assertEquals(409, e.getCode(), "「当前状态不允许这个动作」是 409；实际：" + e.getMessage());
        assertTrue(e.getMessage().contains("重新验收"), "文案必须指路：实际：" + e.getMessage());
        assertEquals(0L, basisRepository.countByAcId(ac.getId()),
                "被拒绝的补挂不得留下任何依据行（否则第一层防线等于没有）");
    }
}
