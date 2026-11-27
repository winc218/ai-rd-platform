package com.bank.aird.service.acceptance;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.acceptance.AcDeclaration;
import com.bank.aird.dto.acceptance.BasisInput;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 重复验收（lead C13a / C13b）。<b>门禁开启上下文</b>。
 *
 * <h3>为什么开启态必须拒绝重复验收</h3>
 * <p>已验收的 AC 直接再 {@code accept}，{@code accept_round} 加一；但<b>上一轮的依据既没作废、
 * 也不属于当前轮</b>——变成一批"既未失效也不生效"的孤儿行。审计问"这条依据到底算不算"，
 * 没人答得出。要么先撤销（走 voidRound 作废这一轮），要么就别动。</p>
 *
 * <h3>为什么这个 409 只在开启态生效</h3>
 * <p>改造前的 {@code accept} 是幂等的（再点一次只刷新 {@code acceptedBy/acceptedAt}），
 * 关闭态加 409 就是行为变更，「关掉就是老系统」当场破；而且关闭态没有依据行，不存在孤儿问题。
 * 关闭态的对照断言在 {@code AcceptanceGateOffZeroDriftTest#closedGateAcceptIsIdempotent}。</p>
 */
@SpringBootTest(properties = "app.acceptance.gate.enabled=true")
@Transactional
class AcceptanceReacceptTest {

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
        Requirement requirement = AcceptanceFixture.requirement(requirementRepository, "reaccept");
        UserStory story = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "reaccept");
        ac = AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "reaccept");
    }

    private AcDeclaration manual(String statement) {
        return new AcDeclaration(List.of(new BasisInput("MANUAL", null, statement, null)), null);
    }

    @Test
    @DisplayName("C13a 开启态已验收再 accept → 409，accept_round 不变、依据表无新增行")
    void secondAcceptIsConflict() {
        acService.accept(ac.getId(), operatorId, manual("第一次验收的依据"));
        long rowsBefore = basisRepository.countByAcId(ac.getId());

        BusinessException e = assertThrows(BusinessException.class,
                () -> acService.accept(ac.getId(), operatorId, manual("第二次验收的依据")));

        assertEquals(409, e.getCode(), "重复验收是「当前状态不允许」；实际：" + e.getMessage());
        assertTrue(e.getMessage().contains("先取消验收"), "文案必须指路（先撤销再验收）：" + e.getMessage());

        AcceptanceCriteria reloaded = acService.getOrThrow(ac.getId());
        assertEquals(1, reloaded.getAcceptRound(),
                "被拒绝的重复验收不得把轮次加一（加一就会出现一轮「既未作废也不生效」的孤儿依据）");
        assertEquals(rowsBefore, basisRepository.countByAcId(ac.getId()),
                "被拒绝的重复验收不得写入新依据");
        assertEquals(1L, rowsBefore, "前提：第一次验收确实写了 1 条依据");
    }

    @Test
    @DisplayName("C13b 开启态 unaccept → accept 必须成功（证明 C13a 的拒绝是有意的，不是坏了）")
    void reacceptAfterUnacceptSucceeds() {
        acService.accept(ac.getId(), operatorId, manual("第 1 轮的依据"));
        acService.unaccept(ac.getId(), operatorId);

        AcceptanceCriteria reaccepted = acService.accept(ac.getId(), operatorId, manual("第 2 轮的依据"));

        assertEquals(2, reaccepted.getAcceptRound(), "先撤销再验收 = 新的一轮");
        assertEquals(2L, basisRepository.countByAcId(ac.getId()), "两轮共 2 行（第 1 轮的行作废但不删）");
        assertEquals(1, acService.listBases(ac.getId(), false).size(), "当前轮只有 1 条有效依据");

        Map<String, Object> vo = acService.toVO(reaccepted);
        assertEquals("C_ACCEPTED_WITH_BASIS", vo.get("acceptanceState"));
        assertEquals(1, vo.get("basisCount"));
    }
}
