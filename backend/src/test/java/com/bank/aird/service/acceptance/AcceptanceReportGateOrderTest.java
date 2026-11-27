package com.bank.aird.service.acceptance;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.StageConfirmService;
import com.bank.aird.support.AcceptanceFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 门禁在确认链里的<b>位置</b>（设计 §9 D24a~e）。门禁开启上下文。
 *
 * <h3>为什么"位置"要单独测</h3>
 * <p>把门禁往上挪一格、往下挪一格，功能看起来都是"会拦"，但后果完全不同：</p>
 * <ul>
 *   <li>挪到<b>角色校验之前</b> → 未授权用户能读到 AC 明细（<b>业务状态泄露</b>）</li>
 *   <li>挪到<b>状态校验之前</b> → 需求还没到 ⑧ 就报 AC 明细（<b>错误阶段泄露</b>）</li>
 *   <li>挪到 <b>transition 之后</b> → 状态已变、审批已写（<b>数据损坏</b>）</li>
 * </ul>
 * <p>这三条各有独立断言；D24c 只断言"每个门禁只对自己的阶段生效"，<b>不</b>去断言"谁先返回"——
 * {@code FEATURE_STORY} 与 {@code TEST_REPORT} 是互斥分支，那个用例构造不出来，
 * 硬写只会得到一条恒绿的假测试。</p>
 */
@SpringBootTest(properties = "app.acceptance.gate.enabled=true")
@Transactional
class AcceptanceReportGateOrderTest {

    private static final Long SPRINT_ID = 7_777_003L;

    @Autowired
    private StageConfirmService stageConfirmService;
    @Autowired
    private AcceptanceCriteriaRepository acRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private SkillExecutionLogRepository skillExecutionLogRepository;

    private com.bank.aird.entity.User qa;
    private com.bank.aird.entity.User dev;
    private com.bank.aird.entity.User reqm;

    @BeforeEach
    void setUp() {
        qa = AcceptanceFixture.user(userRepository, "qa");
        dev = AcceptanceFixture.user(userRepository, "dev");
        reqm = AcceptanceFixture.user(userRepository, "reqm");
    }

    /** ⑧ 待确认需求 + 一条 A 态（未澄清）AC —— 开启态下必然阻断。 */
    private Requirement blockedRequirement(String tag) {
        Requirement requirement = AcceptanceFixture.reportPending(requirementRepository, tag);
        UserStory story = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                SPRINT_ID, tag);
        // 编号用生产形状 AC-{storyCode}-{seq}：D24e 要断言"文案里的编号与库里真实值一致"
        AcceptanceFixture.acOfStory(acRepository, story, tag, AcStatus.NOT_CLARIFIED, null);
        return requirement;
    }

    @Test
    @DisplayName("D24a 角色先于门禁：无 ⑧ 确认权限 → 403 角色文案，且不含任何 AC 计数")
    void roleCheckPrecedesGate() {
        Requirement requirement = blockedRequirement("d24a");

        BusinessException e = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", dev, "确认"));

        assertEquals(403, e.getCode(), "越权必须是 403；实际：" + e.getCode() + " / " + e.getMessage());
        assertTrue(e.getMessage().contains("无权确认该阶段"),
                "文案必须是角色那句：" + e.getMessage());
        // ★ 泄露判据：一个字都不许提到 AC 明细/计数（门禁若排在角色之前，这里会漏出业务状态）
        for (String leak : new String[]{"未澄清", "已澄清未验收", "验收核验", "AC-", "合计"}) {
            assertFalse(e.getMessage().contains(leak),
                    "403 文案泄露了 AC 信息（门禁被挪到了角色校验之前）：含「" + leak + "」→ "
                            + e.getMessage());
        }
    }

    @Test
    @DisplayName("D24b 状态先于门禁：需求不在 ⑧ 待确认 → 409 状态文案（不是 AC 文案）")
    void stateCheckPrecedesGate() {
        // 关键：AC 仍然是 A 态（门禁若排在状态之前，会先报"未澄清 N 条"）
        Requirement requirement = blockedRequirement("d24b");
        requirement.setStatus(RequirementStatus.COMPLETED);   // ← 这条让 D24b 不退化成一个 D5
        requirementRepository.save(requirement);

        BusinessException e = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认"));

        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("不在待确认状态"),
                "必须是状态那句：" + e.getMessage());
        assertFalse(e.getMessage().contains("未澄清"),
                "状态校验必须先于门禁（否则需求还没到 ⑧ 就报 AC 明细 = 错误阶段泄露）："
                        + e.getMessage());
    }

    @Test
    @DisplayName("D24c 两个门禁各只对自己的阶段生效（不写「谁先返回」那种构造不出来的断言）")
    void eachGateFiresOnlyOnItsOwnStage() {
        // ④ 的仓库门禁：需求在 ④ 待确认、无仓库关联、故事里还有 A 态 AC
        Requirement featureStage = new Requirement();
        featureStage.setId(AcceptanceFixture.nextId());
        featureStage.setCode("REQ-ACC-ORDER4-" + featureStage.getId());
        featureStage.setTitle("顺序夹具-④");
        featureStage.setStatus(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM);
        featureStage.setP0Unclosed(0);
        featureStage.setP1Unclosed(0);
        featureStage.setArchived(false);
        featureStage.setCreatedAt(Instant.now());
        featureStage.setUpdatedAt(Instant.now());
        requirementRepository.save(featureStage);
        UserStory story = AcceptanceFixture.sprintStory(userStoryRepository, featureStage.getId(),
                SPRINT_ID, "order4");
        AcceptanceFixture.ac(acRepository, story.getId(), "order4", AcStatus.NOT_CLARIFIED, null);

        BusinessException repoBlocked = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(featureStage.getId(), "FEATURE_STORY", reqm, "确认"));
        assertEquals(409, repoBlocked.getCode());
        // ★ 判据是"被哪句话挡住"，不是"被挡住"：
        //   若 AC 门禁被错误地挪进 FEATURE_STORY 分支，"被拒"这件事两种实现都成立，
        //   只有断言返回的是 ④ 仓库那句，才能区分"④ 拦的"与"AC 拦的"。
        assertTrue(repoBlocked.getMessage().contains("仓库与交付设定")
                        && repoBlocked.getMessage().contains("确认特性与故事"),
                "④ 的确认必须被【仓库门禁那句】拦住（不是 AC 门禁）：" + repoBlocked.getMessage());
        assertFalse(repoBlocked.getMessage().contains("未澄清"),
                "④ 的确认不该被 AC 门禁拦（AC 门禁只认 ⑧）：" + repoBlocked.getMessage());

        // ⑧ 的 AC 门禁：需求在 ⑧ 待确认、同样没有仓库关联 → 只报 AC 那句
        Requirement reportStage = blockedRequirement("order8");
        BusinessException acBlocked = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(reportStage.getId(), "TEST_REPORT", qa, "确认"));
        assertEquals(409, acBlocked.getCode());
        assertTrue(acBlocked.getMessage().contains("未澄清 1 条"),
                "⑧ 的确认必须报 AC 门禁那句：" + acBlocked.getMessage());
    }

    @Test
    @DisplayName("D24d 门禁先于「已人工核对」：先补齐业务事实，再看解析质量兜底")
    void gatePrecedesHumanReviewed() {
        Requirement requirement = blockedRequirement("d24d");
        // 造一条"需人工确认"的 AI 留痕：needsHumanConfirm=true
        SkillExecutionLog log = new SkillExecutionLog();
        log.setId(AcceptanceFixture.nextId());
        log.setRequirementId(requirement.getId());
        log.setStage(com.bank.aird.enums.SkillStageEnum.TEST_REPORT.name());
        log.setExecStatus("SUCCESS");
        log.setExecResultJson("{\"needsHumanConfirm\":true}");
        log.setStartedAt(Instant.now());
        log.setFinishedAt(Instant.now());
        skillExecutionLogRepository.save(log);

        BusinessException e = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认", false));

        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("验收核验"),
                "必须是 AC 门禁那句（先补齐业务事实）：" + e.getMessage());
        assertFalse(e.getMessage().contains("已人工核对"),
                "若先报「请勾选已人工核对」，用户勾完才被告知 AC 没验收，那次勾选白做：" + e.getMessage());
    }

    @Test
    @DisplayName("D24e 否定断言的正向控制：有权限 → 文案含真实编号；无权限 → 不含（不硬编码前缀）")
    void gateMessageCarriesRealCodesOnlyForPermittedUser() {
        Requirement requirement = blockedRequirement("d24e");
        List<AcceptanceCriteria> acs = acRepository
                .findByUserStoryIdOrderByCodeAsc(userStoryRepository
                        .findByRequirementId(requirement.getId()).get(0).getId());
        AcceptanceCriteria ac = acs.get(0);
        String storyCode = userStoryRepository.findByRequirementId(requirement.getId()).get(0).getCode();
        String acCode = ac.getCode();

        // ★ 编号来自库里真实生成的值（US-{reqCode}-{seq} / AC-{storyCode}-{seq}），不硬编码前缀：
        //   US- 里本来就含 S- 子串，写 contains("S-")==false 这类判据会永远为真（假绿）。
        assertTrue(storyCode.startsWith("US-") && storyCode.split("-").length >= 3,
                "夹具的故事编号形状不对，判据失去意义：" + storyCode);
        assertTrue(acCode.startsWith("AC-" + storyCode + "-"),
                "AC 编号必须是 AC-{storyCode}-{seq}（四段，见 CodeGenerator + AcService.generateForStory）："
                        + acCode);

        // 正向控制：有权限的用户 → 文案必须包含这些编号
        BusinessException permitted = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", qa, "确认"));
        assertTrue(permitted.getMessage().contains(storyCode),
                "正向控制失败：有权限时文案必须含故事编号 " + storyCode + "，实际：" + permitted.getMessage());
        assertTrue(permitted.getMessage().contains(acCode),
                "正向控制失败：有权限时文案必须含 AC 编号 " + acCode + "，实际：" + permitted.getMessage());

        // 反向：无权限的用户 → 同一请求、同一数据，响应体不含这些编号
        BusinessException forbidden = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(requirement.getId(), "TEST_REPORT", dev, "确认"));
        assertEquals(403, forbidden.getCode());
        assertFalse(forbidden.getMessage().contains(storyCode),
                "无权限时不得泄露故事编号：" + forbidden.getMessage());
        assertFalse(forbidden.getMessage().contains(acCode),
                "无权限时不得泄露 AC 编号：" + forbidden.getMessage());
    }
}
