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
        // 六态不进关闭态的 VO（零漂移，见 4-e）；但 E 态这件事必须能从库里读出来——
        // 它是开启后「必须重新验收」的唯一依据。
        assertEquals("E_ACCEPTED_GATE_OFF", com.bank.aird.service.acceptance.AcAcceptanceStates
                        .classify(accepted.getStatus(), accepted.getAcceptedAt(), accepted.getAcceptRound(),
                                0, accepted.getExemptAt(), accepted.getGateAtAccept()).name(),
                "关闭期间完成的验收必须是 E 态：开启后要重新验收（否则门禁开启当天历史全通过）");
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
    @DisplayName("判据 4-c-2 守卫顺序：关闭态 + 未验收 → 400（不是 409），最外层的原因先说")
    void gateOffGuardPrecedesNotAcceptedGuard() {
        // 注意：这里刻意**不**先验收。若把「未验收 → 409」挪到「门禁关闭 → 400」前面，
        // 用户会先被告知「去验收」，验收完再点补挂，才被告知「门禁未启用」——试两次才知道根因是配置。
        BusinessException e = assertThrows(BusinessException.class, () -> acService.appendBasis(
                ac.getId(), operatorId, List.of(new BasisInput("MANUAL", null, "关闭态补挂", null))));

        assertEquals(400, e.getCode(),
                "关闭态下这套数据在本部署里根本不存在（GET /bases 404、/acceptance-summary 404），"
                        + "对不存在的资源做写入，正确答案是「不适用」400，与该 AC 是什么状态无关。"
                        + "实际：" + e.getCode() + " / " + e.getMessage());
        assertTrue(e.getMessage().contains("app.acceptance.gate.enabled"),
                "文案必须点名配置键（这才是根因）；实际：" + e.getMessage());
        assertFalse(e.getMessage().contains("未验收的 AC"),
                "不能先报「未验收」：那会把用户引向错误的方向；实际：" + e.getMessage());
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
    @DisplayName("判据 4-e 关闭态 /acs 的 VO 恰好 12 个键（写死），一个不多一个不少")
    void closedGateAcVoHasExactlyTwelveKeys() {
        acService.accept(ac.getId(), operatorId);
        Map<String, Object> vo = acService.toVO(acService.getOrThrow(ac.getId()));

        assertEquals(List.copyOf(LEGACY_KEYS), List.copyOf(vo.keySet()),
                "关闭态的 /acs 响应必须与改造前逐字段相同（本仓无全局 NON_NULL、零 @JsonInclude，"
                        + "多一个 put 就多一个字段）。这里连<b>顺序</b>一起比：前端与快照对比都依赖插入序。"
                        + "实际键集合：" + vo.keySet());
        assertEquals(12, vo.size(), "关闭态键数必须恰好 12");
        // 反向：任何 V45 才有的字段都不得出现在关闭态
        for (String forbidden : new String[]{"acceptanceState", "basisCount", "pendingReason", "basis",
                "acceptRound", "gateAtAccept", "exemptReason", "state", "gateSatisfied"}) {
            assertFalse(vo.containsKey(forbidden),
                    "关闭态不得出现 V45 字段 " + forbidden + "，实际键集合：" + vo.keySet());
        }
    }

    @Test
    @DisplayName("判据 4-f（C13c）关闭态连续两次 accept 必须成功：重复验收 409 只作用于开启态")
    void closedGateAcceptIsIdempotent() {
        acService.accept(ac.getId(), operatorId);
        AcceptanceCriteria second = acService.accept(ac.getId(), operatorId);

        // 改造前的 accept 是幂等的（再点一次只刷新 acceptedBy/acceptedAt）。
        // 若把开启态的「重复验收 → 409」挪出作用域，这条会红——这正是它存在的意义。
        assertEquals(operatorId, second.getAcceptedBy(), "关闭态重复验收必须照旧成功");
        assertEquals(AcceptGateState.GATE_OFF, second.getGateAtAccept());
        assertEquals(2, second.getAcceptRound(), "每验收一次轮次加一（关闭态也一样，只是不采集依据）");
        assertEquals(0L, basisRepository.countByAcId(ac.getId()), "关闭态始终不产生依据");
    }

    /** 改造前那 12 个键（顺序即 LinkedHashMap 的插入序，前端与快照对比都依赖它）。 */
    private static final java.util.LinkedHashSet<String> LEGACY_KEYS = new java.util.LinkedHashSet<>(List.of(
            "id", "userStoryId", "code", "content", "status", "statusLabel",
            "clarifiedBy", "clarifiedByName", "clarifiedAt",
            "acceptedBy", "acceptedByName", "acceptedAt"));
}
