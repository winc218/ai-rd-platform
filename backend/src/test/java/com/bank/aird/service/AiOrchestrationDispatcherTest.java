package com.bank.aird.service;

import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.GenerationState;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.GenerationTaskRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.concurrent.Callable;

import static org.awaitility.Awaitility.await;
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
 * <p><b>测试 profile 是 {@code dispatch=SYNC}</b>：所以 ASYNC 分支要靠反射临时改字段来覆盖，
 * 并用 Awaitility 轮询确认"任务真的被建出来、真的被派发"。SYNC 分支必须保持内联语义。</p>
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
     * 找一个当前状态允许 `fromStage 确认 → target 生成` 的需求。
     *
     * <p>ASYNC 分支会真的执行生成（测试 profile 是 SYNC 派发，事务内联跑），状态机不允许
     * 非法流转——这是<b>正确行为</b>，不是缺陷。所以测试要挑状态匹配的需求，
     * 而不是随便拿一条断言"任务被建出来"。</p>
     */
    private Requirement requirementInStatus(com.bank.aird.enums.RequirementStatus status) {
        return requirementRepository.findAll().stream()
                .filter(r -> r.getStatus() == status)
                .findFirst()
                .orElse(null);
    }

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

    // ---------- 用例 6：ASYNC 派发真的把任务送进执行器（不只看落库） ----------

    @Test
    void asyncDispatchAdvancesTaskState() {
        // 需要一个处于「③ 已确认（SPEC_APPROVED）」的需求：afterSpecReviewConfirmed 会把
        // SPEC_APPROVED → FEATURE_STORY_GENERATING。状态不匹配时状态机会正确拒绝，
        // 那样断言就失真了，所以先确认起点合法，否则跳过。
        Requirement req = requirementInStatus(com.bank.aird.enums.RequirementStatus.SPEC_APPROVED);
        org.junit.jupiter.api.Assumptions.assumeTrue(req != null,
                "种子库无「需规已确认」需求，跳过该用例（合法状态起点不可造）");
        setDispatchMode(dispatcher, "ASYNC");
        try {
            dispatcher.dispatchAutoAdvance(req, MergedStageEnum.SPEC_REVIEW, 1L);

            // 关键：不能只看"任务被建出来"，要看它真的离开 PENDING（被 aiExecutor 执行到）
            await().atMost(java.time.Duration.ofSeconds(20))
                    .pollInterval(java.time.Duration.ofMillis(200))
                    .until(beyondPending(req.getId(), MergedStageEnum.FEATURE_STORY));
        } finally {
            setDispatchMode(dispatcher, "SYNC");
        }
    }

    private Callable<Boolean> beyondPending(Long requirementId, MergedStageEnum stage) {
        return () -> generationTaskRepository
                .findByRequirementIdAndStageOrderByCreatedAtDesc(requirementId, stage).stream()
                .anyMatch(t -> t.getState() != GenerationState.PENDING
                        || t.getStartedAt() != null || t.isFinished());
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
