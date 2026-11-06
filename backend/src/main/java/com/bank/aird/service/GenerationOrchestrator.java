package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SpecDocument;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageApprovalRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Map;

/**
 * 生成任务执行器：把「打回 → 重生成」从同事务原地重跑改为<b>可观测任务</b>。
 *
 * <p>职责：</p>
 * <ol>
 *   <li>任务状态机 PENDING → RUNNING → (SUCCESS | FAILED)；</li>
 *   <li>按阶段分派到 {@link SpecDocService}（③）/ {@link FeatureVersionService}（④）/
 *       {@link PipelineService}（⑧ 重跑）；</li>
 *   <li>生成完成后的状态推进（→ {@code *_PENDING_REVIEW / *_PENDING_CONFIRM}）与
 *       打回记录 {@code responded_at} 回填；</li>
 *   <li>失败落库（{@code state=FAILED + error_message}），需求停在 {@code *_GENERATING}，
 *       由 {@code POST /generation-status/retry} 生成<b>新</b>任务恢复。</li>
 * </ol>
 *
 * <p><b>SYNC / ASYNC 边界（关键）</b>：{@link #run} 在调用方事务内<b>内联</b>执行，
 * 不新开事务（否则测试里用独立连接看不到未提交数据，且会与 {@code requirement} 行锁冲突）；
 * {@link #runAsync} 才用 {@link TransactionTemplate} 开独立事务。</p>
 */
@Service
public class GenerationOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(GenerationOrchestrator.class);

    private final GenerationTaskRepository generationTaskRepository;
    private final RequirementRepository requirementRepository;
    private final StageApprovalRepository stageApprovalRepository;
    private final SpecDocService specDocService;
    private final FeatureVersionService featureVersionService;
    private final PipelineService pipelineService;
    private final StateMachineService stateMachine;
    private final TransactionTemplate transactionTemplate;

    public GenerationOrchestrator(GenerationTaskRepository generationTaskRepository,
                                  RequirementRepository requirementRepository,
                                  StageApprovalRepository stageApprovalRepository,
                                  SpecDocService specDocService,
                                  FeatureVersionService featureVersionService,
                                  PipelineService pipelineService,
                                  StateMachineService stateMachine,
                                  PlatformTransactionManager transactionManager) {
        this.generationTaskRepository = generationTaskRepository;
        this.requirementRepository = requirementRepository;
        this.stageApprovalRepository = stageApprovalRepository;
        this.specDocService = specDocService;
        this.featureVersionService = featureVersionService;
        this.pipelineService = pipelineService;
        this.stateMachine = stateMachine;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * SYNC 模式：在调用方事务内内联执行（与改造前行为逐字一致）。
     *
     * <p>异常<b>不吞</b>：调用方事务整体回滚，测试能立刻看到真实失败（避免假绿）。</p>
     */
    public void run(Long taskId, GenerationContext ctx) {
        execute(taskId, ctx);
    }

    /**
     * ASYNC 模式：<b>两段式事务</b>执行，失败时把 {@code FAILED + error_message} 落库。
     *
     * <p>第一段独立事务只提交 {@code PENDING → RUNNING}，第二段再跑真实生成。
     * 这样做的两个必须理由：</p>
     * <ol>
     *   <li><b>可观测</b>：RUNNING 若与生成逻辑同事务，提交前对外不可见（读写隔离），
     *       前端轮询永远只能看到 PENDING → SUCCESS，{@code progressText} 的「已运行 Ns」永远为 0；</li>
     *   <li><b>可恢复</b>：进程若在生成中崩溃，RUNNING 已在库中，
     *       {@code GenerationTaskRecovery} 才能扫描到并置 FAILED；否则任务永远是 PENDING，重试入口无从判断。</li>
     * </ol>
     *
     * <p>异常在事务外捕获 → 事务已回滚 → 再用新事务写 FAILED，保证失败原因可查、可重试。</p>
     */
    @Async("aiExecutor")
    public void runAsync(Long taskId, GenerationContext ctx) {
        try {
            Boolean started = transactionTemplate.execute(status -> markRunning(taskId));
            if (Boolean.FALSE.equals(started)) {
                return;
            }
            transactionTemplate.executeWithoutResult(status -> execute(taskId, ctx));
        } catch (RuntimeException ex) {
            log.error("[generation] 任务执行失败 taskId={} stage={}", taskId, ctx == null ? null : ctx.stage(), ex);
            persistFailure(taskId, ex);
        }
    }

    /**
     * 独立事务提交 RUNNING 状态。
     *
     * @return true = 本次真正开始执行；false = 任务已结束（重复投递/已被重试接走），直接跳过
     */
    private boolean markRunning(Long taskId) {
        GenerationTask task = generationTaskRepository.findById(taskId)
                .orElseThrow(() -> BusinessException.notFound("生成任务不存在: " + taskId));
        if (task.isFinished()) {
            log.warn("[generation] 任务已结束，跳过重复执行 taskId={} state={}", taskId, task.getState());
            return false;
        }
        task.markRunning();
        generationTaskRepository.save(task);
        return true;
    }

    /** 失败落库（独立事务；仅在没有活动事务时使用，避免污染调用方事务）。 */
    private void persistFailure(Long taskId, Throwable ex) {
        String message = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        if (message.length() > 900) {
            message = message.substring(0, 900);
        }
        final String finalMessage = message;
        try {
            transactionTemplate.executeWithoutResult(status -> {
                generationTaskRepository.findById(taskId).ifPresent(task -> {
                    task.markFailed(finalMessage);
                    generationTaskRepository.save(task);
                });
            });
        } catch (RuntimeException persistEx) {
            log.error("[generation] 失败状态落库失败 taskId={}", taskId, persistEx);
        }
    }

    /** 任务体（调用方事务内执行）。 */
    private void execute(Long taskId, GenerationContext ctx) {
        if (taskId == null || ctx == null) {
            throw new BusinessException(400, "生成任务缺少 taskId 或上下文");
        }
        GenerationTask task = generationTaskRepository.findById(taskId)
                .orElseThrow(() -> BusinessException.notFound("生成任务不存在: " + taskId));
        if (task.isFinished()) {
            log.warn("[generation] 任务已结束，跳过重复执行 taskId={} state={}", taskId, task.getState());
            return;
        }
        task.markRunning();
        generationTaskRepository.save(task);

        int versionTo;
        String revisionNote;
        switch (ctx.stage()) {
            case SPEC_REVIEW -> {
                versionTo = executeSpec(ctx);
                revisionNote = "响应打回意见（第" + ctx.rejectSeq() + "次）：「" + safe(ctx.reason()) + "」"
                        + "；已生成需规第 " + versionTo + " 版（Mock：正文新增「本次修订说明」章节，其余章节沿用模板）";
            }
            case FEATURE_STORY -> {
                versionTo = executeFeatureStory(ctx);
                revisionNote = featureVersionService.revisionNoteFor(ctx, versionTo);
            }
            case TEST_REPORT -> {
                versionTo = executeRetest(ctx);
                revisionNote = "已退回⑤重跑并重出测试报告第 " + versionTo + " 版，返工故事 "
                        + (ctx.isPartialRetest() ? ctx.retestStoryIds().size() + " 条" : "全量")
                        + "（Mock：报告门禁数值为固定值，重跑不改变数值，差异体现在文件级结果与版本记录）";
            }
            default -> throw new BusinessException(400, "不支持的生成阶段: " + ctx.stage());
        }

        task.markSuccess(versionTo, revisionNote);
        generationTaskRepository.save(task);
        // 打回意见闭环：responded_at 回填（时间线「打回 → 生成完成」可追溯）
        if (task.getRejectRecordId() != null) {
            stageApprovalRepository.findById(task.getRejectRecordId()).ifPresent(approval -> {
                approval.setRespondedAt(Instant.now());
                stageApprovalRepository.save(approval);
            });
        }
        log.info("[generation] 任务完成 taskId={} stage={} versionTo={}", taskId, ctx.stage(), versionTo);
    }

    /** ③ 需规重生成：正文追加「本次修订说明」→ 版本 +1 → 回到待评审。 */
    private int executeSpec(GenerationContext ctx) {
        Requirement requirement = requireRequirement(ctx.requirementId());
        SpecDocument doc = specDocService.generate(requirement, ctx);
        stateMachine.transition(requirement, RequirementStatus.SPEC_PENDING_REVIEW, null, "AI",
                "SPEC_GENERATED", Map.of("generationTaskId", String.valueOf(ctx.generationTaskId()),
                        "version", String.valueOf(doc.getVersion()),
                        "reason", safe(ctx.reason())));
        return doc.getVersion();
    }

    /** ④ 特性故事版本化重生成：旧版 active=false（不删除）→ 新版可见 → 回到待确认。 */
    private int executeFeatureStory(GenerationContext ctx) {
        Requirement requirement = requireRequirement(ctx.requirementId());
        int version = featureVersionService.regenerate(requirement, ctx);
        stateMachine.transition(requirement, RequirementStatus.FEATURE_STORY_PENDING_CONFIRM, null, "AI",
                "FEATURE_STORY_GENERATED", Map.of("generationTaskId", String.valueOf(ctx.generationTaskId()),
                        "version", String.valueOf(version)));
        return version;
    }

    /** ⑧ 退回⑤重跑（不重写文档，而是重跑后的新汇总）：⑤⑥⑦ → ⑧ 待确认。 */
    private int executeRetest(GenerationContext ctx) {
        Requirement requirement = requireRequirement(ctx.requirementId());
        pipelineService.runAutoLoopChain(requirement, null, ctx.retestStoryIds(), ctx);
        if (requirement.getStatus() == RequirementStatus.BLOCKED) {
            throw new IllegalStateException("⑤⑥⑦ 重跑未通过，需求已阻断，请先处置阻断记录");
        }
        if (requirement.getStatus() != RequirementStatus.REPORT_PENDING_CONFIRM) {
            throw new IllegalStateException("⑤⑥⑦ 重跑未回到「测试报告待确认」，当前状态："
                    + requirement.getStatus().getLabel());
        }
        return pipelineService.latestTestReportVersion(requirement.getId());
    }

    private Requirement requireRequirement(Long requirementId) {
        return requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
    }

    private String safe(String text) {
        return text == null ? "" : text;
    }

    /** 当前线程是否处于活动事务（诊断用，便于排查 SYNC/ASYNC 混用）。 */
    public boolean inTransaction() {
        return TransactionSynchronizationManager.isActualTransactionActive();
    }
}
