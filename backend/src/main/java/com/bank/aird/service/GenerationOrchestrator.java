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

    /**
     * 失败落库（独立事务）。
     *
     * <p><b>v1.2 P0 修复：必须同时恢复需求状态。</b>异步执行后，「任务状态」与「需求状态」是两套
     * 独立状态：任务标 FAILED 但需求停在 {@code *_GENERATING} 时，用户在页面上看到的是永远转圈，
     * 既不能确认也不能打回，这条需求等于废了。任何失败（解析不收敛、模型超时、上游 5xx）
     * 都必须把需求拉回可操作状态。</p>
     */
    private void persistFailure(Long taskId, Throwable ex) {
        String message = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        if (message.length() > 900) {
            message = message.substring(0, 900);
        }
        final String finalMessage = message;
        try {
            transactionTemplate.executeWithoutResult(status -> {
                GenerationTask task = generationTaskRepository.findById(taskId).orElse(null);
                if (task == null) {
                    return;
                }
                task.markFailed(finalMessage);
                generationTaskRepository.save(task);
                // 关键：把需求从「生成中」拉回来，否则永久卡死
                recoverRequirementAfterFailure(task);
            });
        } catch (RuntimeException persistEx) {
            log.error("[generation] 失败状态落库失败 taskId={}", taskId, persistEx);
        }
    }

    /**
     * 失败后恢复需求状态到<b>可操作</b>状态。
     *
     * <p>策略：生成中（{@code *_GENERATING}）→ 回到该阶段「待确认」态（有产物时）或上一卡点态，
     * 并允许重试。这样用户至少能打回或重试，而不是被锁死。已是终态/卡点态的不动。</p>
     */
    private void recoverRequirementAfterFailure(GenerationTask task) {
        if (task.getRequirementId() == null) {
            return;
        }
        requirementRepository.findById(task.getRequirementId()).ifPresent(requirement -> {
            RequirementStatus current = requirement.getStatus();
            RequirementStatus target = fallbackStatusFor(current, task.getStage());
            if (target == null || target == current) {
                return;
            }
            try {
                stateMachine.transition(requirement, target, null, "AI", "GENERATION_FAILED",
                        Map.of("stage", String.valueOf(task.getStage()),
                                "reason", "生成失败，已回退到可操作状态，可重试"));
                requirementRepository.save(requirement);
                log.warn("[generation] 任务失败后已恢复需求状态 req={} {} → {}",
                        requirement.getId(), current, target);
            } catch (RuntimeException e) {
                // 状态机拒绝（例如目标态不合法）：退一步直接置 BLOCKED，保证不悬挂
                log.warn("[generation] 恢复状态 {} → {} 被拒绝，改置 BLOCKED：{}",
                        current, target, e.getMessage());
                try {
                    stateMachine.transition(requirement, RequirementStatus.BLOCKED, null, "AI",
                            "GENERATION_FAILED", Map.of("reason", "生成失败，需求已阻断，请联系管理员重试"));
                    requirementRepository.save(requirement);
                } catch (RuntimeException ignored) {
                    log.error("[generation] 兜底置 BLOCKED 也失败 req={}，需求可能停在 {}",
                            requirement.getId(), requirement.getStatus());
                }
            }
        });
    }

    /** 生成中状态 → 可操作的回退目标（非生成中返回 null = 不动）。 */
    static RequirementStatus fallbackStatusFor(RequirementStatus current, MergedStageEnum stage) {
        return switch (current) {
            case SPEC_GENERATING -> RequirementStatus.REVIEWED;              // ① 已确认，可重试 ②
            case FEATURE_STORY_GENERATING -> RequirementStatus.SPEC_APPROVED; // ③ 已确认，可重试 ④
            case CODE_GEN_REVIEWING -> RequirementStatus.FEATURE_STORY_PENDING_CONFIRM; // 回到 ④ 待确认
            default -> null;
        };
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
            // ---------- v1.2：卡点确认后的自动推进（ASYNC 路径由 AiOrchestrationDispatcher 派发） ----------
            case SPEC_GENERATE -> {
                // ① 确认 → ② 需规生成
                versionTo = executeSpecGenerate(ctx);
                revisionNote = "① 确认后自动生成需规第 " + versionTo + " 版";
            }
            case CODE_GEN_REVIEW -> {
                // ④ 确认 → ⑤⑥⑦⑧ 自闭环链
                versionTo = executeAutoLoopChain(ctx);
                revisionNote = "④ 确认后自动执行 ⑤⑥⑦⑧，产出测试报告第 " + versionTo + " 版";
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

    /**
     * ① 确认 → ② 需规生成（v1.2 新增）。
     *
     * <p>与 {@link com.bank.aird.service.PipelineService#afterReqReviewConfirmed} 的同步版等价：
     * {@code SPEC_GENERATING} → 生成 → {@code SPEC_PENDING_REVIEW}。差别只在于本方法跑在异步任务里，
     * 状态由 {@code AiOrchestrationDispatcher} 在派发前先置为 {@code SPEC_GENERATING}。</p>
     */
    private int executeSpecGenerate(GenerationContext ctx) {
        Requirement requirement = requireRequirement(ctx.requirementId());
        SpecDocument doc = specDocService.generate(requirement, null);
        stateMachine.transition(requirement, RequirementStatus.SPEC_PENDING_REVIEW, null, "AI",
                "SPEC_GENERATED", Map.of("generationTaskId", String.valueOf(ctx.generationTaskId()),
                        "version", String.valueOf(doc.getVersion())));
        return doc.getVersion();
    }

    /**
     * ④ 确认 → ⑤⑥⑦⑧ 自闭环链（v1.2 新增）。
     *
     * <p>与 {@code PipelineService.afterFeatureStoryConfirmed} 等价，但作为独立任务执行，
     * 避免"确认接口内同步跑完整条链"导致前端 60s 超时。</p>
     */
    private int executeAutoLoopChain(GenerationContext ctx) {
        Requirement requirement = requireRequirement(ctx.requirementId());
        pipelineService.runAutoLoopChain(requirement, null, null, ctx);
        if (requirement.getStatus() == RequirementStatus.BLOCKED) {
            throw new IllegalStateException("⑤⑥⑦ 未通过，需求已阻断，请先处置阻断记录");
        }
        return pipelineService.latestTestReportVersion(requirement.getId());
    }

    private Requirement requireRequirement(Long requirementId) {        return requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
    }

    private String safe(String text) {
        return text == null ? "" : text;
    }

    /** 当前线程是否处于活动事务（诊断用，便于排查 SYNC/ASYNC 混用）。 */
    public boolean inTransaction() {
        return TransactionSynchronizationManager.isActualTransactionActive();
    }

    /**
     * 测试入口：按 taskId 走一次「失败恢复」（与 {@code persistFailure} 内同一条路径）。
     *
     * <p>单独暴露是为了让回归用例能直接验证「失败后需求不悬挂」，而不必构造一次真实的
     * 异步执行 + 异常抛出（那需要跨事务、等待 aiExecutor，用例会脆）。</p>
     */
    void recoverAfterFailureForTest(Long taskId) {
        generationTaskRepository.findById(taskId).ifPresent(this::recoverRequirementAfterFailure);
    }
}
