package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Feature;
import com.bank.aird.entity.FeaturePhaseRecord;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageBlockRecord;
import com.bank.aird.entity.User;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.SubmitTestStatus;
import com.bank.aird.enums.UatStatus;
import com.bank.aird.repository.FeaturePhaseRecordRepository;
import com.bank.aird.repository.FeatureRepository;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageBlockRecordRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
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
 * ⑫ 提测退回 / ⑬ UAT 退回（P1-3）。
 *
 * <p>关键语义：默认 {@code STORY_REWORK} —— 只把特性阶段置退回态，<b>需求状态原地不动</b>，
 * 于是 ⑧ 卡点不会被二次确认破坏；{@code BACK_TO_SPEC_GEN} 才是「拉回 ⑤ 重跑」的强动作，
 * 且必须过投产守卫。</p>
 */
@SpringBootTest
@Transactional
class FeaturePhaseRejectTest {

    @Autowired
    private SubmitTestService submitTestService;
    @Autowired
    private FeatureRepository featureRepository;
    @Autowired
    private FeaturePhaseRecordRepository phaseRecordRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private StageBlockRecordRepository stageBlockRecordRepository;

    @Autowired
    private UserRepository userRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private GenerationTaskRepository generationTaskRepository;
    @Autowired
    private IdGenerator idGenerator;

    private User user(String username) {
        return userRepository.findByUsername(username).orElseThrow();
    }

    /**
     * 补一条「人工指定」的 ReqRepoLink。
     *
     * <p>⑫⑬ 退回重跑与 P0#3 阻断放行共用同一道 ④ 门禁（方案 §3.3.4）：
     * 门禁只放行 {@code source=MANUAL/humanOverridden=true} 或已写
     * {@code REPO_LINK_CONFIRM} 审计留痕的关联，种子数据里的已完成需求原本没有仓库关联，
     * 故这里按人工指定口径补齐。</p>
     */
    private void addManualRepoLink(Long requirementId) {
        ReqRepoLink link = new ReqRepoLink();
        link.setId(idGenerator.nextId());
        link.setRequirementId(requirementId);
        link.setRepoId(repoRepository.findAll().get(0).getId());
        link.setSource(LinkSource.MANUAL);
        link.setReason("门禁用例夹具");
        link.setHumanOverridden(true);
        link.setCreatedAt(Instant.now());
        link.setUpdatedAt(Instant.now());
        reqRepoLinkRepository.save(link);
    }

    private BusinessException assertThrowsWithCode(int code, org.junit.jupiter.api.function.Executable ex) {
        BusinessException e = assertThrows(BusinessException.class, ex);
        assertEquals(code, e.getCode(), "错误码应为 " + code + "，实际消息：" + e.getMessage());
        return e;
    }

    /** 已完成需求下、尚未提测的特性（与既有 SubmitTestServiceTest 同一取材口径）。 */
    private Feature eligibleFeature() {
        return featureRepository.findAll().stream()
                .filter(f -> {
                    Requirement r = requirementRepository.findById(f.getRequirementId()).orElse(null);
                    if (r == null || r.getStatus() != RequirementStatus.COMPLETED) {
                        return false;
                    }
                    return phaseRecordRepository.findByFeatureId(f.getId())
                            .map(rec -> rec.getSubmitTestStatus() == SubmitTestStatus.NOT_SUBMITTED)
                            .orElse(true);
                })
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("演示数据缺少可提测特性"));
    }

    @Test
    void rejectSubmitTestRequiresReasonAndSubmittedStatus() {
        Feature feature = eligibleFeature();
        // 未提测 → 409（只有「已提测」可退回）
        assertThrowsWithCode(409, () ->
                submitTestService.rejectSubmitTest(feature.getId(), user("reqm"), "不该能退回",
                        "STORY_REWORK", null));

        submitTestService.submitTest(feature.getId(), user("reqm"), null);
        // 原因必填 → 400
        assertThrowsWithCode(400, () ->
                submitTestService.rejectSubmitTest(feature.getId(), user("reqm"), "  ", "STORY_REWORK", null));
        // 越权角色 → 403（需需求管理员/QA）
        assertThrowsWithCode(403, () ->
                submitTestService.rejectSubmitTest(feature.getId(), user("dev"), "开发无权退回",
                        "STORY_REWORK", null));
    }

    @Test
    void submitTestRejectKeepsRequirementStatusAndRecordsRound() {
        Feature feature = eligibleFeature();
        Long requirementId = feature.getRequirementId();
        RequirementStatus statusBefore = requirementRepository.findById(requirementId).orElseThrow().getStatus();
        Long storyId = userStoryRepository.findByFeatureId(feature.getId()).get(0).getId();

        submitTestService.submitTest(feature.getId(), user("reqm"), null);
        Map<String, Object> vo = submitTestService.rejectSubmitTest(feature.getId(), user("qa"),
                "故事异常分支未覆盖，退回开发返工", "STORY_REWORK", List.of(storyId));

        // 默认去向只动特性阶段，不动需求状态
        assertEquals(SubmitTestStatus.SUBMIT_TEST_REJECTED, vo.get("submitTestStatus"));
        assertEquals(statusBefore, vo.get("requirementStatus"), "STORY_REWORK 不得改变需求状态");
        assertNull(vo.get("generationTaskId"), "STORY_REWORK 不触发 AI 重跑");
        assertEquals(1, vo.get("rejectRound"));
        assertEquals(List.of(storyId), vo.get("storyIds"));
        assertTrue(((List<?>) vo.get("todosCreatedForRoles")).contains("DEVELOPER"),
                "返工待办应落给开发：" + vo.get("todosCreatedForRoles"));

        FeaturePhaseRecord rec = phaseRecordRepository.findByFeatureId(feature.getId()).orElseThrow();
        assertEquals(SubmitTestStatus.SUBMIT_TEST_REJECTED, rec.getSubmitTestStatus());
        assertEquals(1, rec.getSubmitTestRejectRound());
        assertNotNull(rec.getSubmitTestRejectTime());
        assertNotNull(rec.getSubmitTestRejectOperatorName());
        assertEquals("故事异常分支未覆盖，退回开发返工", rec.getSubmitTestRejectReason());
        assertTrue(rec.getSubmitTestRejectStoryIds().contains(String.valueOf(storyId)));

        // 退回后可重提（不需要额外状态复位）
        submitTestService.submitTest(feature.getId(), user("qa"), "整改后重新提测");
        assertEquals(SubmitTestStatus.SUBMITTED,
                phaseRecordRepository.findByFeatureId(feature.getId()).orElseThrow().getSubmitTestStatus());
    }

    @Test
    void uatRejectRequiresSubmittedAndSetsUatRejected() {
        Feature feature = eligibleFeature();
        // 未提测 → 409
        assertThrowsWithCode(409, () ->
                submitTestService.rejectUat(feature.getId(), user("qa"), "还没提测", "STORY_REWORK", null));

        submitTestService.submitTest(feature.getId(), user("reqm"), null);
        Map<String, Object> vo = submitTestService.rejectUat(feature.getId(), user("reqm"),
                "UAT 结论：审批超时兜底未验证", "STORY_REWORK", null);

        assertEquals(UatStatus.UAT_REJECTED, vo.get("uatStatus"));
        assertEquals(SubmitTestStatus.SUBMITTED, vo.get("submitTestStatus"),
                "STORY_REWORK 不应重置提测状态");
        FeaturePhaseRecord rec = phaseRecordRepository.findByFeatureId(feature.getId()).orElseThrow();
        assertEquals(UatStatus.UAT_REJECTED, rec.getUatStatus());
        assertEquals(1, rec.getUatRejectRound());
        assertNotNull(rec.getUatRejectReason());
    }

    /**
     * ⑫⑬ 退回开发重跑 → <b>停在 ⑦ 阻断</b>（v3.2 ⑦ 降级后的新前置条件）。
     *
     * <p>改动前这条用例断言「重跑后回到 ⑧ 待确认」。⑦ 降级后它只剩一个门禁项：
     * <b>有没有可判定的接口用例执行结果</b>（用例无失败 + 证据可用）。演示库没有任何
     * {@code test_report_ingest} 行，因此重跑会在 ⑦ 判 {@code NOT_VERIFIED / API_REPORT_MISSING}
     * 并阻断——PRD「未收到报告记 NOT_VERIFIED，不判通过也不判失败」。
     *
     * <p>断言特意落到<b>阻断原因与阻断阶段</b>，而不是只断言「抛了异常」：否则哪天它因为别的原因
     * 阻断，这条用例照样绿，等于没测「因为 ⑦ 而阻断」。</p>
     */
    @Test
    void backToSpecGenBlocksAtApiStageWhenNoApiReport() {
        Feature feature = eligibleFeature();
        Long requirementId = feature.getRequirementId();
        assertEquals(RequirementStatus.COMPLETED, requirementRepository.findById(requirementId).orElseThrow().getStatus());
        // ⑫⑬ 退回重跑须先过 ④ 门禁：这里补人工指定关联，让本用例只验「放行后的回退行为」
        addManualRepoLink(requirementId);

        submitTestService.submitTest(feature.getId(), user("reqm"), null);
        // 调用前后各数一次 stage=⑦ 的阻断记录：断言「0 → 1」，才能证明这条记录是**这次调用**产生的。
        // 只断言「存在一条」不够——轮末（AutoLoopOrchestrator）也会写 stage=⑦ 的阻断记录，
        // 且 reason 拼的是同一段 detail，那样根本分不清是拒绝路径挡的还是轮末挡的。
        int blocksBefore = apiCaseBlockCount(requirementId);
        assertEquals(0, blocksBefore, "前置：这条需求此刻不应已有 ⑦ 阻断记录");

        assertThrows(IllegalStateException.class, () ->
                submitTestService.rejectSubmitTest(feature.getId(), user("qa"),
                        "提测结论与 AC 不符，需回到代码生成重跑", "BACK_TO_SPEC_GEN", null));
        // 不再断言异常文案含「阻断」：那是文案断言，且与下面的 BLOCKED 状态重复。
        // 真正钉住「因为 ⑦」的是阻断记录的 stage 与 reason。

        // 需求确实离开终态并进入阻断
        Requirement after = requirementRepository.findById(requirementId).orElseThrow();
        assertEquals(RequirementStatus.BLOCKED, after.getStatus(), "⑦ 未判定 → 需求被阻断");
        assertEquals(1, apiCaseBlockCount(requirementId), "阻断记录应恰好新增 1 条");

        // 阻断必须是因为 ⑦：阶段 + 原因两样都要对得上
        StageBlockRecord block = apiCaseBlockOf(requirementId);
        assertNotNull(block, "应留下 stage=⑦ 的阻断记录（否则无法证明是 ⑦ 挡的）");
        assertEquals(MergedStageEnum.API_CASE_TEST, block.getStage());
        assertTrue(block.getReason().contains("未收到 ⑦"), "阻断原因要说明缺的是 ⑦ 报告：" + block.getReason());
        assertTrue(block.getReason().contains("补交"), "还要给出可操作的下一步：" + block.getReason());
    }

    /** 该需求当前 stage=⑦ 的阻断记录条数（用于「调用前后 0 → 1」的计数断言）。 */
    private int apiCaseBlockCount(Long requirementId) {
        return (int) stageBlockRecordRepository.findAll().stream()
                .filter(b -> requirementId.equals(b.getRequirementId()))
                .filter(b -> b.getStage() == MergedStageEnum.API_CASE_TEST)
                .count();
    }

    /** 取该需求最近一条 ⑦ 阶段的阻断记录。 */
    private StageBlockRecord apiCaseBlockOf(Long requirementId) {
        return stageBlockRecordRepository.findAll().stream()
                .filter(b -> requirementId.equals(b.getRequirementId()))
                .filter(b -> b.getStage() == MergedStageEnum.API_CASE_TEST)
                .max(java.util.Comparator.comparing(StageBlockRecord::getId))
                .orElse(null);
    }

    /**
     * 反向用例（方案 §3.3.4）：无任何 ReqRepoLink 时 {@code BACK_TO_SPEC_GEN} → 409，
     * 需求仍为「已完成」、不新增 generation_task。
     *
     * <p>断言的是「先校验、后写库」：门禁在 {@code stateMachine.transition} 与建任务之前，
     * 被拒时用户补齐仓库后可原地重试。</p>
     */
    @Test
    void backToSpecGenBlockedWhenNoRepoLinkAndKeepsCompleted() {
        Feature feature = eligibleFeature();
        Long requirementId = feature.getRequirementId();
        assertEquals(0L, reqRepoLinkRepository.countByRequirementId(requirementId),
                "前置条件：该种子已完成需求应无任何 ReqRepoLink（有链接则本用例失去意义）");
        int tasksBefore = generationTaskRepository
                .findByRequirementIdAndStageOrderByCreatedAtDesc(requirementId, MergedStageEnum.TEST_REPORT).size();

        submitTestService.submitTest(feature.getId(), user("reqm"), null);
        BusinessException e = assertThrowsWithCode(409, () ->
                submitTestService.rejectSubmitTest(feature.getId(), user("qa"),
                        "未关联仓库时不得退回开发重跑", "BACK_TO_SPEC_GEN", null));

        // 文案中性并给出动作指引
        assertTrue(e.getMessage().contains("仓库与交付设定"), "文案必须指引用户动作：" + e.getMessage());
        assertTrue(e.getMessage().contains("0 个仓库"), "文案必须说明当前关联数：" + e.getMessage());

        // 状态未推进、无生成任务 —— 证明门禁在 transition 与建任务之前（铁律 5）
        assertEquals(RequirementStatus.COMPLETED,
                requirementRepository.findById(requirementId).orElseThrow().getStatus(),
                "被门禁拒绝时需求必须仍为「已完成」");
        assertEquals(tasksBefore, generationTaskRepository
                        .findByRequirementIdAndStageOrderByCreatedAtDesc(requirementId, MergedStageEnum.TEST_REPORT).size(),
                "被门禁拒绝时不得新建 generation_task");
    }
}
