package com.bank.aird.service;

import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.GenerationState;
import com.bank.aird.enums.GenerationTrigger;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.GenerationTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Map;

/**
 * 卡点确认后的 AI 编排派发（方案 §4.3，D4「A 方案」）。
 *
 * <p><b>为什么需要它（问题链）</b>：确认接口原本在<b>一个 HTTP 请求内同步跑完整条 AI 编排</b>。
 * Mock 下 100ms 看不出问题；接真实模型后单次调用 8~15s，④ 确认还会串起 ⑤⑥⑦ 整条自闭环
 * （每故事 × 最多 3 轮）→ 远超前端 60s 超时 → 页面红字报错，但<b>服务端事务可能已提交</b>
 * → 用户重试 → 重复生成。这是产品验收里明确判"不通过"的最坏情形。</p>
 *
 * <p><b>双路径（不可合并）</b>：</p>
 * <ul>
 *   <li><b>SYNC</b>：直接内联调用原 {@code pipelineService.after*Confirmed}，<b>与 v1.1 逐字一致</b>。
 *       测试 profile 就是 SYNC（{@code app.generation.dispatch=SYNC}）。为什么必须保留：
 *       {@code @Transactional} 测试里事务永不提交，{@code afterCommit} 不触发；若测试也走
 *       "建任务 + 异步"，生成永不发生，断言会大面积<b>静默通过</b>（假绿，比失败更危险）。</li>
 *   <li><b>ASYNC</b>（dev/prod）：只做「落 {@code GenerationTask(PENDING)} + 派发」，
 *       真正的 AI 在事务提交后由 {@code aiExecutor} 执行。确认接口因此只做一次状态流转
 *       加一次插入，响应时间与模型无关（H6-a ≤3s）。</li>
 * </ul>
 *
 * <p><b>顺序铁律</b>：调用方必须已完成 {@code stateMachine.transition} 与
 * {@code writeApproval}，再调用本类；本类<b>不</b>触碰状态机与门禁（门禁校验必须仍在
 * transition 之前，否则会出现"提示失败但数据已改"）。</p>
 */
@Service
public class AiOrchestrationDispatcher {

    private static final Logger log = LoggerFactory.getLogger(AiOrchestrationDispatcher.class);

    private final PipelineService pipelineService;
    private final GenerationDispatcher generationDispatcher;
    private final GenerationTaskRepository generationTaskRepository;
    private final StateMachineService stateMachine;
    private final com.bank.aird.repository.RequirementRepository requirementRepository;
    private final com.bank.aird.common.IdGenerator idGenerator;

    @Value("${app.generation.dispatch:ASYNC}")
    private String dispatchMode = "ASYNC";

    public AiOrchestrationDispatcher(PipelineService pipelineService,
                                     GenerationDispatcher generationDispatcher,
                                     GenerationTaskRepository generationTaskRepository,
                                     StateMachineService stateMachine,
                                     com.bank.aird.repository.RequirementRepository requirementRepository,
                                     com.bank.aird.common.IdGenerator idGenerator) {
        this.pipelineService = pipelineService;
        this.generationDispatcher = generationDispatcher;
        this.generationTaskRepository = generationTaskRepository;
        this.stateMachine = stateMachine;
        this.requirementRepository = requirementRepository;
        this.idGenerator = idGenerator;
    }

    /** 当前派发模式（SYNC / ASYNC），供状态查询与排障展示。 */
    public String mode() {
        return isSync() ? "SYNC" : "ASYNC";
    }

    private boolean isSync() {
        return "SYNC".equalsIgnoreCase(dispatchMode == null ? "" : dispatchMode.trim());
    }

    /**
     * 卡点确认后推进到下一阶段。
     *
     * @param requirement 已通过确认（状态机已流转、审批已落库）的需求
     * @param fromStage   刚确认的卡点阶段
     * @param operatorId  操作人
     */
    public void dispatchAutoAdvance(Requirement requirement, MergedStageEnum fromStage, Long operatorId) {
        if (isSync()) {
            // SYNC：内联执行，与 v1.1 完全一致（顺序、异常传播、事务边界都不变）
            log.info("[ai-orchestration] SYNC 内联推进 req={} fromStage={}",
                    requirement.getId(), fromStage);
            switch (fromStage) {
                case REQUIREMENT_REVIEW -> pipelineService.afterReqReviewConfirmed(requirement);
                case SPEC_REVIEW -> pipelineService.afterSpecReviewConfirmed(requirement);
                case FEATURE_STORY -> pipelineService.afterFeatureStoryConfirmed(requirement);
                case TEST_REPORT -> { /* 终态，无后续 */ }
                default -> log.warn("[ai-orchestration] 阶段 {} 无自动推进", fromStage);
            }
            return;
        }
        // ASYNC：只落任务 + 派发，不做模型调用
        MergedStageEnum target = nextStageOf(fromStage);
        if (target == null) {
            return;   // ⑧ 确认 = 全流程完成
        }
        // 先把需求置为「生成中」：状态机不允许 REVIEWED → SPEC_PENDING_REVIEW 直跳，
        // 必须经过 SPEC_GENERATING。这一步在派发前完成，页面立刻能看到"生成中"。
        markGenerating(requirement, target);
        GenerationTask task = enqueue(requirement, target, operatorId);
        log.info("[ai-orchestration] ASYNC 已建任务 taskId={} req={} target={}",
                task.getId(), requirement.getId(), target);
        generationDispatcher.dispatch(task.getId(), GenerationContext.initial(
                requirement.getId(), target, task.getId(), task.getVersionFrom()));
    }

    /**
     * 推进到「生成中」状态（ASYNC 路径专用；SYNC 由被调的 pipeline 方法自己置状态）。
     *
     * <p>状态机没有「已确认 → 下一阶段待确认」的直连边，必须经过 {@code *_GENERATING}。
     * 漏了这一步，异步任务会以「非法状态流转」失败——这正是首轮实测踩到的坑。</p>
     */
    private void markGenerating(Requirement requirement, MergedStageEnum target) {
        com.bank.aird.enums.RequirementStatus generating = switch (target) {
            case SPEC_GENERATE -> com.bank.aird.enums.RequirementStatus.SPEC_GENERATING;
            case FEATURE_STORY -> com.bank.aird.enums.RequirementStatus.FEATURE_STORY_GENERATING;
            case CODE_GEN_REVIEW -> com.bank.aird.enums.RequirementStatus.CODE_GEN_REVIEWING;
            default -> null;
        };
        if (generating != null) {
            stateMachine.transition(requirement, generating, null, "AI", "AUTO_ADVANCE",
                    "自动推进：开始生成「" + target.getLabel() + "」");
            requirementRepository.save(requirement);
        }
    }

    /**
     * 只建任务、不派发（供测试与「人工重试」等只落单的场景）。
     *
     * <p>抽出这个方法是为了让「建任务」这一层能被单独验证：完整 {@link #dispatchAutoAdvance}
     * 在测试 profile（SYNC）下会内联执行整条生成，状态机对非法流转会正确地拒绝——
     * 那是<b>正确行为</b>，但不该妨碍验证"是否落了 PENDING 任务单"。</p>
     *
     * @return 新建（或复用）的任务单；阶段为终态时返回 null
     */
    public GenerationTask enqueueOnly(Requirement requirement, MergedStageEnum fromStage, Long operatorId) {
        MergedStageEnum target = nextStageOf(fromStage);
        if (target == null) {
            return null;
        }
        return enqueue(requirement, target, operatorId);
    }

    /** 卡点阶段 → 自动推进的下一个生成阶段（⑧ 为终态）。 */
    static MergedStageEnum nextStageOf(MergedStageEnum fromStage) {
        return switch (fromStage) {
            case REQUIREMENT_REVIEW -> MergedStageEnum.SPEC_GENERATE;
            case SPEC_REVIEW -> MergedStageEnum.FEATURE_STORY;
            case FEATURE_STORY -> MergedStageEnum.CODE_GEN_REVIEW;
            case TEST_REPORT -> null;
            default -> null;
        };
    }

    /**
     * 建一条 PENDING 任务单。
     *
     * <p><b>去重</b>：同需求同阶段若已有未结束任务（PENDING/RUNNING），直接复用，避免用户
     * 连点两次确认产生两次生成（H6-d）。</p>
     */
    private GenerationTask enqueue(Requirement requirement, MergedStageEnum target, Long operatorId) {
        var existing = generationTaskRepository
                .findTopByRequirementIdAndStageOrderByCreatedAtDesc(requirement.getId(), target);
        if (existing.isPresent() && !existing.get().isFinished()) {
            log.info("[ai-orchestration] 复用未结束任务 taskId={} req={} stage={}",
                    existing.get().getId(), requirement.getId(), target);
            return existing.get();
        }
        GenerationTask task = new GenerationTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(requirement.getId());
        task.setStage(target);
        task.setTriggerType(GenerationTrigger.AUTO_ADVANCE);
        task.setState(GenerationState.PENDING);
        task.setPayloadJson(JsonUtil.toJson(Map.of("autoAdvanceFrom", "STAGE_CONFIRM")));
        task.setCreatedBy(operatorId);
        task.setCreatedAt(Instant.now());
        return generationTaskRepository.save(task);
    }
}
