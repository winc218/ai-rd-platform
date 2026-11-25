package com.bank.aird.service;

import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.GenerationState;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.GenerationTaskRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AiOrchestrationDispatcher} 的双路径用例（方案 §4.3，至少 6 条）。
 *
 * <p><b>为什么要单独测这个类</b>：H6 那四条超时判据（确认 ≤3s、不出现裸网络错误、页面与库一致、
 * 不重复生成）全压在这一层。没有它，真实模型下一次确认就冲破前端 60s，后端可能已落库——
 * 用户看到失败、数据却变了，这是产品明确判"不通过"的最坏情形。</p>
 *
 * <p><b>测试 profile 是 {@code dispatch=SYNC}</b>：所以 ASYNC 分支要靠反射临时改字段来覆盖。
 * 派发链用「自造起点 + 录播派发器」断言，<b>不依赖种子库里正好有某条状态的需求</b>：
 * 原用例靠 {@code assumeTrue} 在种子不匹配时静默跳过，实测已跳过（遗留 #1），
 * 等于这条链路零覆盖而报告仍全绿。</p>
 */
@SpringBootTest
@Transactional
class AiOrchestrationDispatcherTest {

    @Autowired
    private AiOrchestrationDispatcher dispatcher;
    @Autowired
    private GenerationTaskRepository generationTaskRepository;
    @Autowired
    private com.bank.aird.repository.RequirementRepository requirementRepository;
    @Autowired
    private PipelineService pipelineService;
    @Autowired
    private StateMachineService stateMachine;
    @Autowired
    private com.bank.aird.common.IdGenerator idGenerator;

    private static void setDispatchMode(AiOrchestrationDispatcher d, String mode) {
        try {
            var f = AiOrchestrationDispatcher.class.getDeclaredField("dispatchMode");
            f.setAccessible(true);
            f.set(d, mode);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private Requirement someRequirement() {
        return requirementRepository.findAll().stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("缺少种子需求"));
    }

    /**
     * 为什么不再按状态筛需求：ASYNC 分支会真的执行生成，状态机对非法流转会正确拒绝，
     * 于是老写法只能"挑一条状态匹配的需求，挑不到就跳过"。挑不到就等于没测——
     * 起点现在由用例自己造（{@code setStatus(SPEC_APPROVED)}，事务内回滚，不污染种子）。
     */

    // ---------- 用例 1：SYNC 是默认模式 ----------

    @Test
    void syncIsTestProfileDefault() {
        // 测试 profile 显式配了 dispatch=SYNC，这是 307 基线零漂移的前提
        assertTrue("SYNC".equalsIgnoreCase(dispatcher.mode()),
                "测试 profile 必须是 SYNC，否则 @Transactional 测试里 afterCommit 不触发 → 假绿");
    }

    // ---------- 用例 2：阶段映射（⑧ 为终态） ----------

    @Test
    void stageMappingIsExplicit() {
        org.junit.jupiter.api.Assertions.assertEquals(
                MergedStageEnum.SPEC_GENERATE, AiOrchestrationDispatcher.nextStageOf(MergedStageEnum.REQUIREMENT_REVIEW));
        org.junit.jupiter.api.Assertions.assertEquals(
                MergedStageEnum.FEATURE_STORY, AiOrchestrationDispatcher.nextStageOf(MergedStageEnum.SPEC_REVIEW));
        org.junit.jupiter.api.Assertions.assertEquals(
                MergedStageEnum.CODE_GEN_REVIEW, AiOrchestrationDispatcher.nextStageOf(MergedStageEnum.FEATURE_STORY));
        org.junit.jupiter.api.Assertions.assertNull(
                AiOrchestrationDispatcher.nextStageOf(MergedStageEnum.TEST_REPORT), "⑧ 确认即终态，无后续阶段");
    }

    // ---------- 用例 3：SYNC 不建任务（与 v1.1 行为一致） ----------

    @Test
    void syncDoesNotCreateGenerationTask() {
        Requirement req = someRequirement();
        long before = countTasks(req.getId());

        // 用终态阶段：SYNC 下为无操作分支，用来验证"SYNC 不产生任务单"
        dispatcher.dispatchAutoAdvance(req, MergedStageEnum.TEST_REPORT, 1L);

        org.junit.jupiter.api.Assertions.assertEquals(before, countTasks(req.getId()),
                "SYNC 模式不得建任务单（否则测试事务不提交、afterCommit 不触发 → 假绿）");
    }

    private long countTasks(Long requirementId) {
        return generationTaskRepository
                .findByRequirementIdAndStateIn(requirementId, java.util.List.of(GenerationState.values()))
                .size();
    }

    // ---------- 用例 4：ASYNC 建任务并派发 ----------

    @Test
    void asyncCreatesTaskForTargetStage() {
        Requirement req = someRequirement();
        long before = countTasks(req.getId());

        // 只验「建任务」这一层：完整 dispatch 在 SYNC 下会内联跑生成，状态机拒绝非法流转是正确行为
        GenerationTask task = dispatcher.enqueueOnly(req, MergedStageEnum.SPEC_REVIEW, 1L);

        org.junit.jupiter.api.Assertions.assertNotNull(task, "必须建出目标阶段任务单");
        assertEquals(MergedStageEnum.FEATURE_STORY, task.getStage(), "③ 确认后目标阶段是 ④ 特性故事");
        assertEquals(com.bank.aird.enums.GenerationTrigger.AUTO_ADVANCE, task.getTriggerType());
        assertEquals(GenerationState.PENDING, task.getState(), "新建任务必须是 PENDING");
        assertTrue(countTasks(req.getId()) > before, "任务必须真的落库");
    }

    // ---------- 用例 5：同阶段未结束任务复用（H6-d 不重复生成） ----------

    @Test
    void unfinishedTaskForSameStageIsReused() {
        Requirement req = someRequirement();
        GenerationTask first = dispatcher.enqueueOnly(req, MergedStageEnum.SPEC_REVIEW, 1L);
        GenerationTask second = dispatcher.enqueueOnly(req, MergedStageEnum.SPEC_REVIEW, 1L);

        org.junit.jupiter.api.Assertions.assertNotNull(first);
        org.junit.jupiter.api.Assertions.assertNotNull(second);
        assertEquals(first.getId(), second.getId(),
                "同阶段已有未结束任务时必须复用（否则连点确认会重复生成）");
    }

    // ---------- 用例 6：ASYNC 派发真的把任务交给派发器（不只看落库） ----------

    /**
     * 记录派发调用的替身。
     *
     * <p>为什么不直接用真的 {@link GenerationDispatcher}：测试 profile 是 SYNC，真派发会在
     * 本事务内联跑完整条生成（要真模型、要产物、要几秒到几十秒），断言会变成"生成跑完没"，
     * 而不是"派发这一步有没有发生"。这里要钉死的唯一一环是：
     * <b>{@code dispatchAutoAdvance} 把刚落的 taskId 交给了派发器</b>。
     * 漏掉这一步，任务会永远停在 PENDING 且没有任何报错——正是最难发现的一类缺陷。</p>
     */
    private static final class RecordingDispatcher extends GenerationDispatcher {
        private final List<Long> taskIds = new java.util.ArrayList<>();
        private final List<GenerationContext> contexts = new java.util.ArrayList<>();
        /** 派发那一刻需求的状态——用来钉"先置生成中、再派发"的顺序。 */
        private final List<RequirementStatus> requirementStatusAtDispatch = new java.util.ArrayList<>();
        private java.util.function.Supplier<Requirement> statusSource = () -> null;

        RecordingDispatcher() {
            super(null);
        }

        @Override
        public void dispatch(Long taskId, GenerationContext ctx) {
            taskIds.add(taskId);
            contexts.add(ctx);
            Requirement r = statusSource.get();
            requirementStatusAtDispatch.add(r == null ? null : r.getStatus());
        }
    }

    @Test
    @DisplayName("ASYNC：确认后必须把 taskId 交给派发器，且需求先进「生成中」")
    void asyncDispatchHandsTaskToDispatcher() {
        // 起点自己造：原用例依赖"种子库里正好有一条 SPEC_APPROVED"，种子变了就 assumeTrue
        // 静默跳过（2026-11-25 遗留 #1），等于这条链没有覆盖。自造起点后判据不再依赖种子。
        Requirement req = someRequirement();
        req.setStatus(RequirementStatus.SPEC_APPROVED);
        requirementRepository.save(req);

        RecordingDispatcher recorder = new RecordingDispatcher();
        recorder.statusSource = () -> req;
        AiOrchestrationDispatcher asyncDispatcher = new AiOrchestrationDispatcher(
                pipelineService, recorder, generationTaskRepository, stateMachine,
                requirementRepository, idGenerator);
        setDispatchMode(asyncDispatcher, "ASYNC");

        asyncDispatcher.dispatchAutoAdvance(req, MergedStageEnum.SPEC_REVIEW, 1L);

        assertEquals(1, recorder.taskIds.size(),
                "ASYNC 必须且只能派发一次（漏派发 → 任务永远 PENDING；派两次 → 重复生成）");
        Long taskId = recorder.taskIds.get(0);
        assertNotNull(taskId, "派发必须带 taskId，不能只传上下文");

        GenerationTask task = generationTaskRepository.findById(taskId)
                .orElseThrow(() -> new AssertionError("派发的 taskId 必须已落库，否则执行器查不到任务"));
        assertEquals(MergedStageEnum.FEATURE_STORY, task.getStage(), "③ 确认后目标阶段是 ④ 特性故事");
        assertEquals(GenerationState.PENDING, task.getState(), "派发时任务必须是 PENDING（执行器负责改成 RUNNING）");
        assertEquals(taskId, recorder.contexts.get(0).generationTaskId(),
                "上下文里的任务 ID 必须与派发的 taskId 一致（不一致会让执行器更新错行）");
        assertEquals(MergedStageEnum.FEATURE_STORY, recorder.contexts.get(0).stage());

        // 顺序铁律：先置「生成中」再派发（否则异步任务会以非法状态流转失败）。
        // 断言打在"派发那一刻"，不是"跑完之后"——否则把两行的顺序调换，测试照样绿。
        assertEquals(RequirementStatus.FEATURE_STORY_GENERATING,
                recorder.requirementStatusAtDispatch.get(0),
                "派发那一刻需求必须已是「特性故事生成中」；若为「需规已确认」说明先派发后改状态，顺序反了");
    }

    // ---------- 用例 7：⑧ 终态无目标阶段 ----------

    @Test
    void terminalStageHasNoTarget() {
        Requirement req = someRequirement();
        org.junit.jupiter.api.Assertions.assertNull(
                dispatcher.enqueueOnly(req, MergedStageEnum.TEST_REPORT, 1L),
                "⑧ 确认即终态，不应建任何任务");
    }
}
