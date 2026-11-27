package com.bank.aird.service.acceptance;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.acceptance.AcDeclaration;
import com.bank.aird.dto.acceptance.BasisInput;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcceptGateState;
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

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>关闭态的零漂移</b>（设计 §11 T02 判据 4）。默认配置（{@code app.acceptance.gate.enabled=false}）。
 *
 * <p>关闭态的要求不是"差不多一样"，而是：</p>
 * <ol>
 *   <li>{@code accept} 与升级前逐字一致——写 acceptedBy/acceptedAt、不改澄清态、不产生依据；</li>
 *   <li>唯一新增的是两个可空列的写入（{@code acceptRound=1}、{@code gateAtAccept=GATE_OFF}），
 *       它们不改变任何既有响应字段；</li>
 *   <li><b>带表态的验收必须 400</b>：静默忽略会让人以为依据存下来了，比报错更糟。</li>
 * </ol>
 *
 * <p>第 3 条是本批的反证目标之一：删掉 {@code accept} 里那个分支，本类的
 * {@link #acceptWithDeclarationIsRejectedWhenGateOff()} 会立刻红。</p>
 */
@SpringBootTest
@Transactional
class AcceptanceGateOffZeroDriftTest {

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
        Requirement requirement = AcceptanceFixture.requirement(requirementRepository, "gate-off");
        UserStory story = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "gate-off");
        ac = AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "off");
    }

    @Test
    @DisplayName("判据 4-a 关闭态验收：旧行为不变 + 打上 GATE_OFF 历史标记 + 轮次=1 + 不产生依据")
    void closedGateAcceptKeepsLegacyBehaviourAndMarksGateOff() {
        AcceptanceCriteria accepted = acService.accept(ac.getId(), operatorId);

        assertEquals(operatorId, accepted.getAcceptedBy());
        assertTrue(accepted.getAcceptedAt() != null, "旧行为：必须写验收时间");
        assertEquals(AcceptGateState.GATE_OFF, accepted.getGateAtAccept(),
                "关闭态必须留下显式标记：开启后要靠它认出「这次验收当时没采集依据」");
        assertEquals(1, accepted.getAcceptRound(), "首次验收的轮次是 1");
        assertNull(accepted.getExemptReason(), "关闭态不采集免证声明");

        assertEquals(0L, basisRepository.countByAcId(ac.getId()),
                "关闭态不产生任何依据行（关闭 = 不采集）");

        Map<String, Object> vo = acService.toVO(ac);
        assertEquals("E_ACCEPTED_GATE_OFF", vo.get("state"),
                "关闭期间完成的验收是 E 态：开启后必须重新验收（否则门禁开启当天历史全通过）");
        assertEquals(Boolean.FALSE, vo.get("gateSatisfied"));
        assertEquals(Boolean.TRUE, vo.get("needsReaccept"));
    }

    @Test
    @DisplayName("判据 4-b（反证目标）关闭态带表态 → 400，文案点名配置键")
    void acceptWithDeclarationIsRejectedWhenGateOff() {
        BusinessException e = assertThrows(BusinessException.class, () -> acService.accept(
                ac.getId(), operatorId,
                new AcDeclaration(List.of(new BasisInput("MANUAL", null, "关闭态的声明", null)), null)));

        assertEquals(400, e.getCode(), "关闭态带表态是「请求本身不完整/不适用」，不是 409；实际：" + e.getMessage());
        assertTrue(e.getMessage().contains("门禁未启用时不采集验收依据"),
                "静默忽略会让人以为依据已经存下来了，所以必须报错并说清原因；实际：" + e.getMessage());
        assertTrue(e.getMessage().contains("app.acceptance.gate.enabled"),
                "文案必须点名配置键，否则用户不知道去哪里开；实际：" + e.getMessage());
        assertEquals(0L, basisRepository.countByAcId(ac.getId()), "被拒绝的请求不得落任何依据");
        assertNull(acService.getOrThrow(ac.getId()).getAcceptedAt(), "被拒绝的请求不得留下验收记录");
    }

    @Test
    @DisplayName("判据 4-c 关闭态补挂依据 → 400（关闭 = 不采集，没有例外）")
    void appendBasisRejectedWhenGateOff() {
        acService.accept(ac.getId(), operatorId);
        BusinessException e = assertThrows(BusinessException.class, () -> acService.appendBasis(
                ac.getId(), operatorId, List.of(new BasisInput("MANUAL", null, "关闭态补挂", null))));
        assertEquals(400, e.getCode());
        assertEquals(0L, basisRepository.countByAcId(ac.getId()));
    }

    @Test
    @DisplayName("判据 4-d 关闭态撤销：清 acceptedBy/acceptedAt/gate 标记，acceptRound 保留并递增")
    void closedGateUnacceptClearsAcceptanceButKeepsRound() {
        acService.accept(ac.getId(), operatorId);
        acService.unaccept(ac.getId(), operatorId);

        AcceptanceCriteria afterUnaccept = acService.getOrThrow(ac.getId());
        assertNull(afterUnaccept.getAcceptedBy());
        assertNull(afterUnaccept.getAcceptedAt());
        assertNull(afterUnaccept.getGateAtAccept(), "撤销后不得留着「那次验收当时开关是什么」的标记");
        assertEquals(1, afterUnaccept.getAcceptRound(),
                "acceptRound 不清零：『验收过又撤销了』与『从没验收过』是两种事实");

        AcceptanceCriteria reaccepted = acService.accept(ac.getId(), operatorId);
        assertEquals(2, reaccepted.getAcceptRound(), "再次验收 = 原值 + 1");
    }

    @Test
    @DisplayName("判据 4-e /acs 的 VO 是 additive：12 个旧 key 一个不少，新 key 只是追加")
    void acVoKeepsAllLegacyKeys() {
        acService.accept(ac.getId(), operatorId);
        Map<String, Object> vo = acService.toVO(acService.getOrThrow(ac.getId()));

        for (String legacyKey : new String[]{"id", "userStoryId", "code", "content", "status", "statusLabel",
                "clarifiedBy", "clarifiedByName", "clarifiedAt", "acceptedBy", "acceptedByName", "acceptedAt"}) {
            assertTrue(vo.containsKey(legacyKey), "旧字段 " + legacyKey + " 不能消失（additive 而不是替换）");
        }
        assertEquals(Boolean.FALSE, vo.get("gateSatisfied"), "关闭态的 E 不满足门禁");
        assertTrue(vo.get("basis") instanceof List, "basis 永不为 null（无依据为 []），实际：" + vo.get("basis"));
    }
}
