package com.bank.aird.service;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Feature;
import com.bank.aird.entity.FeaturePhaseRecord;
import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.GenerationState;
import com.bank.aird.enums.GenerationTrigger;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RejectTarget;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.SubmitTestStatus;
import com.bank.aird.repository.FeaturePhaseRecordRepository;
import com.bank.aird.repository.FeatureRepository;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 待办重塑（P0-2）：打回/重做待办落给<b>重做方</b>，不再错挂到打回人；
 * ⑫⑬ 退回产出 {@code FEATURE_PHASE_REWORK} 待办；达上限产出 {@code STAGE_ESCALATION} 待办。
 */
@SpringBootTest
@Transactional
class TodoReworkOwnershipTest {

    @Autowired
    private TodoService todoService;
    @Autowired
    private GenerationTaskRepository generationTaskRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private FeatureRepository featureRepository;
    @Autowired
    private FeaturePhaseRecordRepository phaseRecordRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private StageRejectService stageRejectService;
    @Autowired
    private StageApprovalRepository stageApprovalRepository;
    @Autowired
    private RbacService rbacService;
    @Autowired
    private IdGenerator idGenerator;

    private User user(String username) {
        return userRepository.findByUsername(username).orElseThrow();
    }

    /**
     * 取一条指定状态的演示需求。
     *
     * <p><b>为什么必须按 id 排序，不能直接用 {@code findAll()} 的返回顺序</b>：那个查询没有
     * {@code ORDER BY}，返回顺序取决于库的物理行序，而演示数据里同状态的需求不止一条。
     * 顺序一变，取到的就是另一条（可能已被别的用例改过），用例于是时红时绿——
     * 实测 4 次全量运行红 1 次、单独跑却绿，正是这个形态。这里按 id 升序取第一条，
     * 把「取哪条」钉死。</p>
     *
     * <p>只改测试取数，不改生产查询：生产里 {@code findAll()} 的调用点若无序，那是另一个问题，
     * 不该借这条用例顺手扩大。</p>
     */
    private Requirement requirementOf(RequirementStatus status) {
        return requirementRepository.findAll().stream()
                .filter(r -> r.getStatus() == status)
                .min(Comparator.comparing(Requirement::getId,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .orElseThrow(() -> new IllegalStateException("演示数据缺少状态 " + status + " 的需求"));
    }

    private GenerationTask runningTask(Long requirementId, MergedStageEnum stage) {
        GenerationTask task = new GenerationTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(requirementId);
        task.setStage(stage);
        task.setTriggerType(GenerationTrigger.REJECT_REGENERATE);
        task.setState(GenerationState.PENDING);
        task.setReasonText("故事拆分粒度过粗");
        task.setCreatedAt(Instant.now());
        return generationTaskRepository.save(task);
    }

    private List<Map<String, Object>> todosOfType(User user, String type) {
        return todoService.todosOf(user).stream()
                .filter(m -> type.equals(m.get("type")))
                .toList();
    }

    @Test
    void featureStoryReworkTodoGoesToReqManagerNotQa() {
        Requirement req = requirementOf(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM);
        runningTask(req.getId(), MergedStageEnum.FEATURE_STORY);

        List<Map<String, Object>> reqmRework = todosOfType(user("reqm"), "STAGE_REWORK");
        assertTrue(reqmRework.stream().anyMatch(m -> req.getId().equals(m.get("requirementId"))),
                "④ 重做方（需求管理员）应收到 STAGE_REWORK");
        // 重做方不是 QA：不应看到该需求的返工待办
        assertFalse(todosOfType(user("qa"), "STAGE_REWORK").stream()
                        .anyMatch(m -> req.getId().equals(m.get("requirementId"))),
                "QA 不是 ④ 的重做方，不应收到该返工待办");
        // 打回人视角：开发人员是 ③/④ 的打回方，但同样不是重做方
        assertFalse(todosOfType(user("dev"), "STAGE_REWORK").stream()
                        .anyMatch(m -> req.getId().equals(m.get("requirementId"))),
                "打回人不该收到自己打回的返工待办");
    }

    @Test
    void testReportReworkTodoGoesToDeveloperAndQa() {
        Requirement req = requirementOf(RequirementStatus.REPORT_PENDING_CONFIRM);
        runningTask(req.getId(), MergedStageEnum.TEST_REPORT);

        for (String username : List.of("dev", "qa")) {
            assertTrue(todosOfType(user(username), "STAGE_REWORK").stream()
                            .anyMatch(m -> req.getId().equals(m.get("requirementId"))),
                    username + " 是 ⑧ 重跑的重做方，应收到返工待办");
        }
        assertFalse(todosOfType(user("reqm"), "STAGE_REWORK").stream()
                        .anyMatch(m -> req.getId().equals(m.get("requirementId"))),
                "需求管理员不是 ⑧ 重跑的重做方");
    }

    @Test
    void forcedManualRejectProducesEscalationTodo() {
        Requirement req = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        User dev = user("dev");
        for (int i = 1; i <= 3; i++) {
            stageRejectService.reject(req.getId(), "SPEC_REVIEW", dev, "第" + i + "次",
                    RejectTarget.MANUAL_EDIT, null, null);
        }
        // 第 4 次转人工 → escalation 级别 FORCED_MANUAL（人工出口不被阈值拦截）
        stageRejectService.reject(req.getId(), "SPEC_REVIEW", dev, "第4次转人工",
                RejectTarget.MANUAL_EDIT, null, null);

        List<Map<String, Object>> escalation = todosOfType(dev, "STAGE_ESCALATION");
        assertTrue(escalation.stream().anyMatch(m -> req.getId().equals(m.get("requirementId"))),
                () -> {
                    // 诊断（只在失败时求值）：这条用例是"同一份代码、全量跑时红绿交替"的形态，
                    // 只报一句「没收到」等于没线索。把「谁的角色」「最近一条打回是哪条」「到底算出了哪些待办」都打出来。
                    List<StageApproval> rejects = stageApprovalRepository
                            .findByRequirementIdAndStageOrderByOperateTimeAsc(req.getId(), "SPEC_REVIEW");
                    return "达上限后卡点角色应收到 STAGE_ESCALATION 待办"
                            + " | roles=" + rbacService.roleCodesOf(dev.getId())
                            + " | todos=" + todoService.todosOf(dev).stream()
                            .map(m -> m.get("type") + "@" + m.get("requirementId")).toList()
                            + " | status=" + requirementRepository.findById(req.getId())
                            .map(r -> String.valueOf(r.getStatus())).orElse("?")
                            + " | rejects=" + rejects.stream()
                            .map(a -> "id=" + a.getId() + ",seq=" + a.getRejectSeq()
                                    + ",level=" + a.getEscalationLevel()
                                    + ",operateTime=" + a.getOperateTime()
                                    + ",respondedAt=" + a.getRespondedAt())
                            .toList();
                });
        escalation = todosOfType(dev, "STAGE_ESCALATION");
        String desc = escalation.stream()
                .filter(m -> req.getId().equals(m.get("requirementId")))
                .findFirst().orElseThrow().get("description").toString();
        assertTrue(desc.contains("转人工编辑"), "待办文案应引导人工出口：" + desc);
    }

    @Test
    void rejectedFeatureProducesFeaturePhaseReworkTodo() {
        Feature feature = featureRepository.findByRequirementId(
                        requirementOf(RequirementStatus.COMPLETED).getId()).stream()
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("演示数据缺少已完成需求下的特性"));
        FeaturePhaseRecord rec = phaseRecordRepository.findByFeatureId(feature.getId()).orElseThrow();
        rec.setSubmitTestStatus(SubmitTestStatus.SUBMIT_TEST_REJECTED);
        rec.setSubmitTestRejectReason("异常分支未覆盖");
        rec.setSubmitTestRejectRound(1);
        rec.setUpdatedAt(Instant.now());
        phaseRecordRepository.save(rec);

        List<Map<String, Object>> rework = todosOfType(user("dev"), "FEATURE_PHASE_REWORK");
        Map<String, Object> item = rework.stream()
                .filter(m -> feature.getId().equals(m.get("featureId")))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("退回态特性应产出 FEATURE_PHASE_REWORK 待办"));
        assertNotNull(item.get("description"));
        assertTrue(item.get("description").toString().contains("异常分支未覆盖"), item.toString());
        assertEquals(1, item.get("rejectRound"));
    }

    @Test
    void confirmTodoDescriptionMentionsRejectRoundAfterRegenerate() {
        Requirement req = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        // ③ 打回并重生成（SYNC 内联，回到待评审）
        stageRejectService.reject(req.getId(), "SPEC_REVIEW", user("dev"), "需规缺少异常分支",
                RejectTarget.REGENERATE, null, null);

        Map<String, Object> confirmTodo = todosOfType(user("dev"), "STAGE_CONFIRM").stream()
                .filter(m -> req.getId().equals(m.get("requirementId")))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("待确认需求应产出 STAGE_CONFIRM 待办"));
        String desc = String.valueOf(confirmTodo.get("description"));
        assertTrue(desc.contains("第 1 次打回意见"), "确认待办应说明响应了第几次意见：" + desc);
    }
}
