package com.bank.aird.service.acceptance;

import com.bank.aird.controller.FeatureStoryController;
import com.bank.aird.dto.acceptance.AcDeclaration;
import com.bank.aird.dto.acceptance.BasisInput;
import com.bank.aird.entity.AcceptanceBasis;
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
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PutMapping;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 只追加 / 按轮作废 / 轮次隔离（设计 §9 T-C 的 C8~C12）。<b>门禁开启上下文</b>。
 *
 * <p><b>本类钉的是本轮最容易做成"看起来对"的地方</b>：撤销后依据不是被删掉而是被打上失效标记
 * （行数不减），重新验收不会把上一轮的作废依据算回"当前有效依据"。后者（C10）是 lead 发现 2
 * 的全部意义——没有 {@code accept_round} 时它只能靠"当前未作废的都是这一轮的"去推断。</p>
 */
@SpringBootTest(properties = "app.acceptance.gate.enabled=true")
@Transactional
class AcceptanceBasisAppendOnlyTest {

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
        Requirement requirement = AcceptanceFixture.requirement(requirementRepository, "append-only");
        UserStory story = AcceptanceFixture.story(userStoryRepository, requirement.getId(), "append-only");
        ac = AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "only");
    }

    private AcDeclaration twoManualBases() {
        return new AcDeclaration(List.of(
                new BasisInput("MANUAL", null, "演示会现场逐条走查通过（第一条）", null),
                new BasisInput("MANUAL", null, "客户确认单已回签（第二条）", "SIGN-2026-11-26")), null);
    }

    private AcDeclaration oneExempt(String reason) {
        return new AcDeclaration(null, new AcDeclaration.ExemptInput(reason));
    }

    @Test
    @DisplayName("C8 撤销验收：行数不减、两条都打失效标记、AC 的 acceptRound 仍为 1")
    void unacceptVoidsWithoutDeletingRows() {
        acService.accept(ac.getId(), operatorId, twoManualBases());
        assertEquals(2L, basisRepository.countByAcId(ac.getId()));

        acService.unaccept(ac.getId(), operatorId);

        assertEquals(2L, basisRepository.countByAcId(ac.getId()),
                "撤销验收不得删依据行：依据是历史，删了就无法审计当时凭什么验收的");
        List<AcceptanceBasis> rows = basisRepository.findByAcIdOrderBySeqAsc(ac.getId());
        for (AcceptanceBasis row : rows) {
            assertTrue(Boolean.TRUE.equals(row.getVoidedByUnaccept()),
                    "seq=" + row.getSeq() + " 的依据必须被标记失效（撤销验收的作用范围就是这一轮）");
            assertNotNull(row.getVoidedAt(), "失效标记与失效时间必须同进同出");
        }
        assertEquals(0, basisRepository
                        .findByAcIdAndAcceptRoundAndVoidedByUnacceptFalseOrderBySeqAsc(ac.getId(), 1).size(),
                "撤销后第 1 轮不得再有「当前有效依据」");

        AcceptanceCriteria reloaded = acService.getOrThrow(ac.getId());
        assertEquals(1, reloaded.getAcceptRound(),
                "unaccept 不清零 acceptRound：『曾经验收到第几轮』是排障与界面都要的事实"
                        + "（清零后就分不出『从没验收过』与『验收过又撤销了』）");
        assertEquals(null, reloaded.getAcceptedAt());
    }

    @Test
    @DisplayName("C9 撤销后再验收 + 补挂 1 条 → 总行数 3，新行 round=2 / seq=3（不重用 1、2）")
    void reacceptStartsNewRoundAndSeqKeepsGrowing() {
        acService.accept(ac.getId(), operatorId, twoManualBases());
        acService.unaccept(ac.getId(), operatorId);
        acService.accept(ac.getId(), operatorId, oneExempt("本条为文案类验收条件，交付物为需规正文本身"));
        acService.appendBasis(ac.getId(), operatorId,
                List.of(new BasisInput("MANUAL", null, "补充：客户邮件确认", "MAIL-20261126")));

        assertEquals(3L, basisRepository.countByAcId(ac.getId()),
                "两轮共 3 行：作废行不删、新行追加");

        List<AcceptanceBasis> rows = basisRepository.findByAcIdOrderBySeqAsc(ac.getId());
        assertEquals(List.of(1, 2, 3), rows.stream().map(AcceptanceBasis::getSeq).toList(),
                "seq 跨轮单调递增：作废行的序号不重用，否则审计无法按序号指认某一条依据");
        assertEquals(List.of(1, 1, 2), rows.stream().map(AcceptanceBasis::getAcceptRound).toList(),
                "第 1 轮两条 + 第 2 轮一条；新行必须写第 2 轮");
    }

    @Test
    @DisplayName("C10 撤销→重验收后，第 1 轮的作废依据不得出现在「当前有效依据」里")
    void priorRoundVoidedBasisNeverComesBack() {
        acService.accept(ac.getId(), operatorId, twoManualBases());
        acService.unaccept(ac.getId(), operatorId);
        acService.accept(ac.getId(), operatorId, oneExempt("本条为文案类验收条件"));
        acService.appendBasis(ac.getId(), operatorId,
                List.of(new BasisInput("MANUAL", null, "第 2 轮的唯一依据", null)));

        List<AcceptanceBasis> currentRound = basisRepository
                .findByAcIdAndAcceptRoundAndVoidedByUnacceptFalseOrderBySeqAsc(ac.getId(), 2);
        assertEquals(1, currentRound.size(),
                "第 2 轮只有 1 条有效依据；第 1 轮那 2 条已作废，按轮次隔离不得回来");
        assertEquals(3, currentRound.get(0).getSeq());

        Map<String, Object> vo = acService.toVO(acService.getOrThrow(ac.getId()));
        assertEquals("C_ACCEPTED_WITH_BASIS", vo.get("acceptanceState"));
        assertEquals(1, vo.get("basisCount"),
                "列表 VO 的 basisCount 必须只数「当前轮 ∧ 未作废」：把第 1 轮那 2 条算进来就等于"
                        + "「撤销 → 重验收」根本没隔离");
        assertEquals(1, acService.listBases(ac.getId(), false).size(),
                "依据明细（默认只当前轮）必须是 1 条，实际 " + acService.listBases(ac.getId(), false).size());
        assertEquals(3, acService.listBases(ac.getId(), true).size(),
                "includeVoided=true 时审计视图必须是全部 3 条（行数不减）");
    }

    @Test
    @DisplayName("C11 voidRound(acId, 1) 只影响第 1 轮：第 2 轮的行保持未作废")
    void voidRoundOnlyAffectsGivenRound() {
        acService.accept(ac.getId(), operatorId, twoManualBases());
        acService.unaccept(ac.getId(), operatorId);
        acService.accept(ac.getId(), operatorId, oneExempt("本条为文案类验收条件"));
        acService.appendBasis(ac.getId(), operatorId,
                List.of(new BasisInput("MANUAL", null, "第 2 轮唯一依据", null)));

        int voided = basisRepository.voidRound(ac.getId(), 1, java.time.Instant.now());
        assertEquals(0, voided, "第 1 轮的行在第 2 轮开始前就已作废，再作废一次影响 0 行（幂等）");

        List<AcceptanceBasis> round2 = basisRepository
                .findByAcIdAndAcceptRoundAndVoidedByUnacceptFalseOrderBySeqAsc(ac.getId(), 2);
        assertEquals(1, round2.size(), "「作废该轮」不是「作废全部」：第 2 轮的行必须还在");

        // 把轮次参数换成「另一个轮次」也必须只动那一轮（不是"无条件全部作废"）
        int voidedRound99 = basisRepository.voidRound(ac.getId(), 99, java.time.Instant.now());
        assertEquals(0, voidedRound99, "不存在的轮次不得误伤任何行");
        assertEquals(1, basisRepository
                .findByAcIdAndAcceptRoundAndVoidedByUnacceptFalseOrderBySeqAsc(ac.getId(), 2).size());
    }

    @Test
    @DisplayName("C12 结构断言：唯一的 UPDATE 只改失效两列，且补挂接口签名里没有 basisId")
    void noApiCanRewriteExistingBasisRows() {
        List<Method> modifyingMethods = Arrays.stream(AcceptanceBasisRepository.class.getMethods())
                .filter(method -> method.isAnnotationPresent(Modifying.class))
                .toList();
        assertEquals(1, modifyingMethods.size(),
                "依据表的 @Modifying 方法必须恰好一个（= 打失效标记）；"
                        + "再多一个就意味着「依据不可改」被打开了口子，实际：" + modifyingMethods);

        Method voidRound = modifyingMethods.get(0);
        assertEquals("voidRound", voidRound.getName());
        String jpql = voidRound.getAnnotation(Query.class).value();
        for (String immutableColumn : new String[]{"b.kind", "b.factId", "b.factVerdictJson",
                "b.statement", "b.refText", "b.seq", "b.acceptRound", "b.acId"}) {
            assertFalse(jpql.contains("set " + immutableColumn),
                    "唯一的 UPDATE 不得改写 " + immutableColumn + "：依据一经写入永不修改。JPQL=" + jpql);
        }
        assertTrue(jpql.contains("b.acceptRound = :round"),
                "作废必须带轮次条件——写成「作废该 AC 全部未作废行」在当前调用顺序下结果相同，"
                        + "但那是靠巧合，不是靠约束。JPQL=" + jpql);

        Method appendEndpoint = Arrays.stream(FeatureStoryController.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(PutMapping.class))
                .filter(method -> Arrays.asList(method.getAnnotation(PutMapping.class).value())
                        .contains("/acs/{id}/bases"))
                .findFirst().orElseThrow(() -> new AssertionError("找不到补挂依据的端点"));
        assertEquals(List.of(Long.class, AcDeclaration.class),
                Arrays.stream(appendEndpoint.getParameterTypes()).toList(),
                "补挂接口的签名只能是 (acId, body)：出现 basisId 之类的入参就能改既有依据了");
    }
}
