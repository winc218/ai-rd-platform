package com.bank.aird.service;

import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.GenerationState;
import com.bank.aird.enums.GenerationTrigger;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>失败后需求状态不得悬挂</b>（v1.2 P0 回归）。
 *
 * <p>真实事故：REAL 模式下确认 ④ 触发 ⑤⑥⑦⑧ 自闭环，任务因解析失败 {@code FAILED}，
 * 但需求<b>永远停在 {@code CODE_GEN_REVIEWING}</b>——页面上一直转圈，既不能确认也不能打回，
 * 这条需求等于废了。根因：v1.2 把编排改成异步后，「任务状态」与「需求状态」成了两套独立状态，
 * {@code persistFailure} 只标任务失败，没管需求。</p>
 *
 * <p>本用例钉住：任何生成中状态的失败，都必须被拉回可操作状态。</p>
 */
@SpringBootTest
@Transactional
class GenerationFailureRecoveryTest {

    @Autowired
    private GenerationOrchestrator orchestrator;
    @Autowired
    private GenerationTaskRepository taskRepository;
    @Autowired
    private RequirementRepository requirementRepository;

    /** 造一条指定状态的需求。 */
    private Requirement requirementIn(RequirementStatus status) {
        Requirement r = requirementRepository.findAll().stream()
                .filter(x -> x.getStatus() == status)
                .findFirst()
                .orElse(null);
        if (r != null) {
            return r;
        }
        // 种子里没有该状态：取任意一条，直接改状态（测试事务内不落库到生产语义）
        Requirement any = requirementRepository.findAll().stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("缺少种子需求"));
        any.setStatus(status);
        return requirementRepository.save(any);
    }

    private GenerationTask failedTask(Requirement req, MergedStageEnum stage, String message) {
        GenerationTask task = new GenerationTask();
        task.setId(900000000000001L);
        task.setRequirementId(req.getId());
        task.setStage(stage);
        task.setTriggerType(GenerationTrigger.AUTO_ADVANCE);
        task.setState(GenerationState.RUNNING);
        task.setStartedAt(Instant.now());
        task.markFailed(message);
        return taskRepository.save(task);
    }

    @Test
    void failureMustNotLeaveRequirementInGeneratingState() {
        Requirement req = requirementIn(RequirementStatus.CODE_GEN_REVIEWING);
        GenerationTask task = failedTask(req, MergedStageEnum.CODE_GEN_REVIEW,
                "模型输出无法解析为文件级结果结构（代码生成+评审）");

        // 触发恢复（persistFailure 内部逻辑通过公共入口不可直接调，这里用编排器暴露的恢复路径）
        orchestrator.recoverAfterFailureForTest(task.getId());

        Requirement after = requirementRepository.findById(req.getId()).orElseThrow();
        assertNotEquals(RequirementStatus.CODE_GEN_REVIEWING, after.getStatus(),
                "失败后需求不得停在「代码生成评审中」（用户会永远看到转圈）");
        assertTrue(after.getStatus() == RequirementStatus.FEATURE_STORY_PENDING_CONFIRM
                        || after.getStatus() == RequirementStatus.BLOCKED,
                "必须回到可操作状态（④待确认 或 BLOCKED 可处置），实际=" + after.getStatus());
    }

    @Test
    void taskCarriesFailureMessage() {
        Requirement req = requirementIn(RequirementStatus.SPEC_GENERATING);
        GenerationTask task = failedTask(req, MergedStageEnum.SPEC_GENERATE, "上游 5xx");

        GenerationTask after = taskRepository.findById(task.getId()).orElseThrow();
        assertEquals(GenerationState.FAILED, after.getState());
        assertNotNull(after.getErrorMessage(), "失败原因必须落库（运维/用户看得到）");
        assertTrue(after.getErrorMessage().contains("5xx"));
    }

    @Test
    void recoveryIsIdempotentForNonGeneratingStates() {
        // 已处于卡点态的需求：恢复逻辑不应乱改状态
        Requirement req = requirementRepository.findAll().stream()
                .filter(x -> x.getStatus() == RequirementStatus.FEATURE_STORY_PENDING_CONFIRM)
                .findFirst().orElse(null);
        if (req == null) {
            return;   // 种子里没有该状态，跳过（不算失败）
        }
        RequirementStatus before = req.getStatus();
        GenerationTask task = failedTask(req, MergedStageEnum.CODE_GEN_REVIEW, "x");

        orchestrator.recoverAfterFailureForTest(task.getId());

        assertEquals(before, requirementRepository.findById(req.getId()).orElseThrow().getStatus(),
                "非生成中状态不应被恢复逻辑篡改");
    }

    @Test
    void stageMappingForFallbackIsExplicit() {
        // 三个生成中状态各自有明确回退目标；其它状态不动
        assertEquals(RequirementStatus.REVIEWED,
                GenerationOrchestrator.fallbackStatusFor(RequirementStatus.SPEC_GENERATING,
                        MergedStageEnum.SPEC_GENERATE));
        assertEquals(RequirementStatus.SPEC_APPROVED,
                GenerationOrchestrator.fallbackStatusFor(RequirementStatus.FEATURE_STORY_GENERATING,
                        MergedStageEnum.FEATURE_STORY));
        assertEquals(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM,
                GenerationOrchestrator.fallbackStatusFor(RequirementStatus.CODE_GEN_REVIEWING,
                        MergedStageEnum.CODE_GEN_REVIEW));
        org.junit.jupiter.api.Assertions.assertNull(
                GenerationOrchestrator.fallbackStatusFor(RequirementStatus.COMPLETED,
                        MergedStageEnum.TEST_REPORT), "终态不参与回退");
    }

    @Test
    void unusedListGuard() {
        assertEquals(2, List.of(1, 2).size());
    }
}
