package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SpecDocument;
import com.bank.aird.entity.User;
import com.bank.aird.enums.GenerationState;
import com.bank.aird.enums.GenerationTrigger;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RejectTarget;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 生成任务生命周期与读侧（P0-1 / P0-2）：PENDING → RUNNING → SUCCESS / FAILED，
 * 失败重试生成<b>新</b>任务，悬挂任务回收，打回时间线查询。
 *
 * <p>SYNC 模式下派发即内联执行，因此「派发返回 = 任务已结束」可作为确定性断言，
 * 不引入 Awaitility 轮询与线程调度抖动。</p>
 */
@SpringBootTest
@Transactional
class GenerationTaskLifecycleTest {

    @Autowired
    private GenerationDispatcher generationDispatcher;
    @Autowired
    private GenerationOrchestrator generationOrchestrator;
    @Autowired
    private GenerationStatusService generationStatusService;
    @Autowired
    private GenerationTaskRecovery generationTaskRecovery;
    @Autowired
    private GenerationTaskRepository generationTaskRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private StageRejectService stageRejectService;
    @Autowired
    private StageApprovalQueryService stageApprovalQueryService;
    @Autowired
    private StateMachineService stateMachine;
    @Autowired
    private com.bank.aird.repository.SpecDocumentRepository specDocumentRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Requirement requirementOf(RequirementStatus status) {
        return requirementRepository.findAll().stream()
                .filter(r -> r.getStatus() == status)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("演示数据缺少状态 " + status + " 的需求"));
    }

    private User user(String username) {
        return userRepository.findByUsername(username).orElseThrow();
    }

    private GenerationTask newTask(Long requirementId, MergedStageEnum stage, GenerationState state,
                                   Integer versionFrom, Instant startedAt) {
        GenerationTask task = new GenerationTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(requirementId);
        task.setStage(stage);
        task.setTriggerType(GenerationTrigger.REJECT_REGENERATE);
        task.setState(state);
        task.setReasonText("用例造的生成任务");
        task.setVersionFrom(versionFrom);
        task.setCreatedAt(Instant.now());
        task.setStartedAt(startedAt);
        return generationTaskRepository.save(task);
    }

    @Test
    void dispatcherRunsInlineInTestProfile() {
        // application-test.yml 固定 SYNC —— 这是「218 个既有用例语义不漂移」的前提
        assertEquals("SYNC", generationDispatcher.mode());
    }

    @Test
    void syncDispatchCompletesTaskWithVersionAndTimestamps() {
        Requirement req = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        int baselineSpecVersion = specDocumentRepository.findTopByRequirementIdOrderByVersionDesc(req.getId())
                .map(SpecDocument::getVersion).orElse(0);
        GenerationTask task = newTask(req.getId(), MergedStageEnum.SPEC_REVIEW,
                GenerationState.PENDING, baselineSpecVersion, null);
        // 真实链路里打回会先把需求置「生成中」，再派发；此处对齐同一前置
        stateMachine.transition(req, RequirementStatus.SPEC_GENERATING, null, "AI",
                "TEST_REJECT_REGENERATE", Map.of("generationTaskId", String.valueOf(task.getId())));

        generationDispatcher.dispatch(task.getId(),
                new GenerationContext(req.getId(), MergedStageEnum.SPEC_REVIEW, task.getId(),
                        "需规缺少异常分支", 1, 1, null));

        GenerationTask done = generationTaskRepository.findById(task.getId()).orElseThrow();
        assertEquals(GenerationState.SUCCESS, done.getState());
        assertNotNull(done.getStartedAt(), "RUNNING 应写入开始时间（用于前端『已运行 Ns』）");
        assertNotNull(done.getFinishedAt());
        assertEquals(baselineSpecVersion + 1, done.getVersionTo(), "需规重生成后版本应 +1");
        assertNotNull(done.getRevisionNote());
        assertTrue(done.isFinished());
    }

    @Test
    void syncExecutionDoesNotSwallowFailure() {
        // 不存在的需求 → 生成必然失败；SYNC 必须抛出（否则测试会假绿）
        GenerationTask task = newTask(-1L, MergedStageEnum.SPEC_REVIEW, GenerationState.PENDING, 1, null);
        assertThrows(BusinessException.class, () ->
                generationOrchestrator.run(task.getId(),
                        new GenerationContext(-1L, MergedStageEnum.SPEC_REVIEW, task.getId(), "x", 1, 1, null)));
    }

    @Test
    void retryOnlyAppliesToFailedTask() {
        Requirement req = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        User admin = user("admin");
        GenerationTask pending = newTask(req.getId(), MergedStageEnum.SPEC_REVIEW, GenerationState.PENDING, 1, null);

        BusinessException e = assertThrows(BusinessException.class, () ->
                generationStatusService.retry(req.getId(), pending.getId(), admin));
        assertEquals(409, e.getCode(), "非失败任务不可重试：" + e.getMessage());
    }

    @Test
    void retryCreatesNewTaskAndReusesRejectReason() {
        Requirement req = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        User admin = user("admin");
        GenerationTask failed = newTask(req.getId(), MergedStageEnum.SPEC_REVIEW, GenerationState.FAILED, 1, null);
        failed.markFailed("模型超时");
        generationTaskRepository.save(failed);

        Map<String, Object> vo = generationStatusService.retry(req.getId(), failed.getId(), admin);
        Long newTaskId = (Long) vo.get("generationTaskId");
        assertNotEquals(failed.getId(), newTaskId, "重试必须生成新任务，不复用失败任务");

        GenerationTask origin = generationTaskRepository.findById(failed.getId()).orElseThrow();
        assertEquals(GenerationState.FAILED, origin.getState(), "原失败任务保持 FAILED，作为历史留痕");
        GenerationTask retried = generationTaskRepository.findById(newTaskId).orElseThrow();
        assertEquals(GenerationTrigger.MANUAL_RETRY, retried.getTriggerType());
        assertEquals("用例造的生成任务", retried.getReasonText(), "应沿用原打回原因");
        assertEquals(GenerationState.SUCCESS, retried.getState(), "SYNC 下重试立即执行完成");
    }

    @Test
    void recoveryMarksStaleRunningTaskAsFailed() {
        Requirement req = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        // 一小时前开始、至今仍 RUNNING → 视为进程重启遗留
        GenerationTask stale = newTask(req.getId(), MergedStageEnum.SPEC_REVIEW, GenerationState.RUNNING,
                1, Instant.now().minusSeconds(3600));

        generationTaskRecovery.run(null);

        GenerationTask recovered = generationTaskRepository.findById(stale.getId()).orElseThrow();
        assertEquals(GenerationState.FAILED, recovered.getState());
        assertNotNull(recovered.getErrorMessage());
        assertTrue(recovered.getErrorMessage().contains("进程重启"), recovered.getErrorMessage());
    }

    @Test
    void statusOfExposesTaskProgressAndDispatchMode() {
        Requirement req = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        GenerationTask task = newTask(req.getId(), MergedStageEnum.SPEC_REVIEW, GenerationState.PENDING, 1, null);

        Map<String, Object> status = generationStatusService.statusOf(req.getId(), "SPEC_REVIEW");
        assertEquals("SYNC", status.get("dispatchMode"));
        assertEquals(Boolean.TRUE, status.get("running"), "未结束的任务应让前端继续轮询");
        @SuppressWarnings("unchecked")
        Map<String, Object> taskVO = (Map<String, Object>) status.get("task");
        assertEquals(task.getId(), taskVO.get("id"));
        assertEquals(GenerationState.PENDING, taskVO.get("state"));
        assertTrue(String.valueOf(taskVO.get("progressText")).contains("排队中"),
                "进度文案应说明排队中：" + taskVO.get("progressText"));
    }

    @Test
    void stageApprovalTimelineEnrichesRejectWithGenerationResult() {
        Requirement req = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        int baselineSpecVersion = specDocumentRepository.findTopByRequirementIdOrderByVersionDesc(req.getId())
                .map(SpecDocument::getVersion).orElse(0);
        stageRejectService.reject(req.getId(), "SPEC_REVIEW", user("dev"), "需规缺少异常分支",
                RejectTarget.REGENERATE, null, null);

        List<Map<String, Object>> timeline = stageApprovalQueryService.list(req.getId(), "SPEC_REVIEW", "REJECT", 10);
        assertFalse(timeline.isEmpty(), "打回后时间线应有记录");
        Map<String, Object> latest = timeline.get(0);
        assertEquals(RejectTarget.REGENERATE, latest.get("rejectTarget"));
        assertEquals(1, latest.get("rejectSeq"));
        assertEquals(GenerationState.SUCCESS, latest.get("generationState"));
        assertEquals(baselineSpecVersion + 1, latest.get("artifactVersion"), "应回显生成出的新一轮版本");
        assertNotNull(latest.get("revisionNote"));
        assertNotNull(latest.get("respondedAt"), "生成完成后应回填响应时间");
    }

    @Test
    void stageApprovalTimelineRejectsBadLimit() {
        Requirement req = requirementOf(RequirementStatus.SPEC_PENDING_REVIEW);
        BusinessException e = assertThrows(BusinessException.class, () ->
                stageApprovalQueryService.list(req.getId(), null, null, 201));
        assertEquals(400, e.getCode());
    }
}
