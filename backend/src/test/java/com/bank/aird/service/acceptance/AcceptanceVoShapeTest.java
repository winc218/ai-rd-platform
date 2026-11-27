package com.bank.aird.service.acceptance;

import com.bank.aird.dto.acceptance.AcDeclaration;
import com.bank.aird.dto.acceptance.BasisInput;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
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

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 开启态 {@code /acs} 的 VO 形状（lead 最终裁决：条件扩展）。<b>门禁开启上下文</b>。
 *
 * <p><b>为什么要把键集合写死</b>：响应形状随配置变化是这笔交易的代价，唯一的护栏就是
 * "两个形状都被逐字钉住"。写 {@code vo.size() > 12} 或"包含某几个键"都拦不住
 * "顺手多加一个字段"，而多加的那一个在关闭态会直接把零漂移破掉。</p>
 *
 * <p>关闭态的对应断言在 {@code AcceptanceGateOffZeroDriftTest}（默认上下文）。</p>
 */
@SpringBootTest(properties = "app.acceptance.gate.enabled=true")
@Transactional
class AcceptanceVoShapeTest {

    /** 改造前的 12 个键。 */
    private static final LinkedHashSet<String> LEGACY_KEYS = new LinkedHashSet<>(List.of(
            "id", "userStoryId", "code", "content", "status", "statusLabel",
            "clarifiedBy", "clarifiedByName", "clarifiedAt",
            "acceptedBy", "acceptedByName", "acceptedAt"));

    /** 开启态 = 12 + 4。 */
    private static final LinkedHashSet<String> GATE_ON_KEYS = new LinkedHashSet<>() {{
        addAll(LEGACY_KEYS);
        add("acceptanceState");
        add("acceptanceStateLabel");
        add("basisCount");
        add("pendingReason");
    }};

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

    private Long operatorId;
    private AcceptanceCriteria ac;

    @BeforeEach
    void setUp() {
        operatorId = AcceptanceFixture.user(userRepository, "reqm").getId();
        Requirement requirement = AcceptanceFixture.requirement(requirementRepository, "vo-shape");
        UserStory story = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "vo-shape");
        ac = AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "vo");
    }

    @Test
    @DisplayName("开启态：/acs 的 VO 恰好 16 个键（12 旧 + acceptanceState/acceptanceStateLabel/basisCount/pendingReason）")
    void gateOnAcVoHasExactlySixteenKeys() {
        acService.accept(ac.getId(), operatorId, new AcDeclaration(
                List.of(new BasisInput("MANUAL", null, "演示会逐条走查通过", "MTG-2026-11-26")), null));

        Map<String, Object> vo = acService.toVO(acService.getOrThrow(ac.getId()));

        assertEquals(List.copyOf(GATE_ON_KEYS), List.copyOf(vo.keySet()),
                "开启态键集合必须是 12 + 4，实际：" + vo.keySet());
        assertEquals(16, vo.size());
        assertEquals("C_ACCEPTED_WITH_BASIS", vo.get("acceptanceState"));
        // 标签与枚举同构于既有的 status/statusLabel：中文只能来自后端（前端零字面量）
        assertEquals("已验收、有依据", vo.get("acceptanceStateLabel"),
                "六态必须有中文短标签，否则前端只能自己映射枚举名（等于把文案搬进 .tsx）");
        assertEquals(1, vo.get("basisCount"));
        assertNull(vo.get("pendingReason"), "C 态没有待办，pendingReason 必须为 null（null 就是「无需处理」）");
        // 依据明细不在列表 VO 里：它走 GET /acs/{id}/bases（一屏 50 条 AC 不该带 50 份依据明细）
        assertFalse(vo.containsKey("basis"), "列表 VO 不得内嵌依据明细，实际键集合：" + vo.keySet());
    }

    @Test
    @DisplayName("标签与原因分工：标签说「现在是什么状态」，原因说「你该做什么」")
    void pendingReasonExplainsWhatToDo() {
        // 未验收 → B 态：有标签、有原因
        Map<String, Object> notAccepted = acService.toVO(ac);
        assertEquals("B_CLARIFIED_NOT_ACCEPTED", notAccepted.get("acceptanceState"));
        assertEquals("已澄清、未验收", notAccepted.get("acceptanceStateLabel"),
                "六态必须有中文短标签，否则前端只能自己映射枚举名（等于把文案搬进 .tsx）");
        assertTrue(String.valueOf(notAccepted.get("pendingReason")).contains("未"),
                "未验收的 AC 必须给出待办说明；实际：" + notAccepted.get("pendingReason"));

        // 模拟"核验未启用期间完成"（E 态）：直接置库，写路径在开启态不会产出这种行
        AcceptanceCriteria entity = acService.getOrThrow(ac.getId());
        entity.setAcceptedBy(operatorId);
        entity.setAcceptedAt(java.time.Instant.now());
        entity.setAcceptRound(1);
        entity.setGateAtAccept(com.bank.aird.enums.AcceptGateState.GATE_OFF);
        acRepository.save(entity);

        Map<String, Object> gateOffState = acService.toVO(acService.getOrThrow(ac.getId()));
        assertEquals("E_ACCEPTED_GATE_OFF", gateOffState.get("acceptanceState"));
        assertEquals("已验收、核验未启用期间完成", gateOffState.get("acceptanceStateLabel"),
                "E 与 F 的短标签必须不同：『知道当时没开』与『不知道当时开没开』是两种事实");
        assertEquals(0, gateOffState.get("basisCount"));
        assertTrue(String.valueOf(gateOffState.get("pendingReason")).contains("重新验收"),
                "E 态必须明说要重新验收（否则门禁开启那天用户不知道为什么昨天还行）；实际："
                        + gateOffState.get("pendingReason"));
    }
}
