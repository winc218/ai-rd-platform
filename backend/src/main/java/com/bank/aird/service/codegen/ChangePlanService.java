package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.codegen.ChangePlanConfirmRequest;
import com.bank.aird.dto.codegen.ChangePlanVO;
import com.bank.aird.entity.CodeGenChangePlan;
import com.bank.aird.entity.CodeGenChangePlanItem;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.repository.CodeGenChangePlanItemRepository;
import com.bank.aird.repository.CodeGenChangePlanRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.service.AuditLogService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 改动计划（P0-1）：读 / 确认 / 放弃。
 *
 * <h3>确认的并发正确性只靠一条条件 UPDATE</h3>
 * <p>{@code UPDATE ... WHERE id=? AND status='PENDING'}，影响 0 行就说明别人先动了，
 * <b>直接返回当前状态、不生成</b>。不写成"先查再改"：两个人同时点确认时，
 * 后者会读到 PENDING 然后各生成一次——两次模型调用、两份 token，
 * 而本功能存在的意义正是省钱。</p>
 *
 * <h3>失败时计划状态不回滚</h3>
 * <p>{@code CONFIRMED} 说的是"人确认过"这件事<b>已经发生</b>；生成失败是任务的 {@code FAILED}。
 * 把计划回退成 {@code PENDING} 会让人以为自己没点过，再点一次又是一次生成。</p>
 */
@Service
public class ChangePlanService {

    private static final Logger log = LoggerFactory.getLogger(ChangePlanService.class);

    private final CodeGenChangePlanRepository planRepository;
    private final CodeGenChangePlanItemRepository itemRepository;
    private final CodeGenTaskRepository taskRepository;
    private final PlatformGenCoordinator coordinator;
    private final AuditLogService auditLogService;

    /**
     * 状态跃迁专用事务（<b>REQUIRES_NEW</b>）。
     *
     * <p>为什么不用 {@code @Transactional} 标在 {@link #confirm} 上：那些方法后面要调
     * {@code coordinator.continueWithConfirmedPlan}——一次含模型调用与四次外部 HTTP 的长操作。
     * 把它关进事务，会在整段网络时间里持有连接，且任何一步失败都会把"人已经确认过"这件事一起回滚，
     * 于是用户看到计划仍是待确认、再点一次 → 又一次生成。</p>
     *
     * <p>为什么必须 REQUIRES_NEW 而不是 REQUIRED：确认后会立即开始生成，
     * 而生成失败是<b>另一个事实</b>（任务是 FAILED）。跃迁必须先独立提交，
     * 否则失败回滚会把"确认"抹掉。</p>
     */
    private final TransactionTemplate transitionTx;

    public ChangePlanService(CodeGenChangePlanRepository planRepository,
                             CodeGenChangePlanItemRepository itemRepository,
                             CodeGenTaskRepository taskRepository,
                             PlatformGenCoordinator coordinator,
                             AuditLogService auditLogService,
                             PlatformTransactionManager transactionManager) {
        this.planRepository = planRepository;
        this.itemRepository = itemRepository;
        this.taskRepository = taskRepository;
        this.coordinator = coordinator;
        this.auditLogService = auditLogService;
        this.transitionTx = new TransactionTemplate(transactionManager);
        this.transitionTx.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * 某任务的当前计划（<b>纯读</b>，不改任何状态）。
     *
     * @param taskId 任务
     * @return 计划视图；<b>该任务没有计划时返回 {@code null}</b>（开关关闭 / 模式B / 尚未出计划，
     *         都是正常形态，不是错误）
     */
    public ChangePlanVO getByTask(Long taskId) {
        if (taskId == null) {
            return null;
        }
        return planRepository.findByTaskId(taskId).map(this::toVO).orElse(null);
    }

    /** 按 id 读计划；不存在 → 404。 */
    public ChangePlanVO get(Long changePlanId) {
        return toVO(requirePlan(changePlanId));
    }

    /**
     * 确认并继续生成。
     *
     * @param changePlanId 计划
     * @param request      保留清单（<b>空 → 400</b>）+ 备注
     * @param operatorId   操作人
     * @param operatorName 操作人姓名
     * @return 确认后的计划视图（生成结果看任务）
     */
    public ChangePlanVO confirm(Long changePlanId, ChangePlanConfirmRequest request,
                                Long operatorId, String operatorName) {
        CodeGenChangePlan plan = requirePlan(changePlanId);
        // ① 空清单必须在任何写操作之前挡掉：它不是"全部保留"，是"一个都不留"。
        List<String> keepPaths = normalize(request == null ? null : request.paths());
        if (keepPaths.isEmpty()) {
            throw BusinessException.badRequest(
                    "没有保留任何文件，这不是一次合法的确认。若想放弃这次计划，请用「放弃这次计划」；"
                            + "若想全部保留，请至少勾选一个文件。");
        }
        List<CodeGenChangePlanItem> items = itemRepository.findByPlanIdOrderByFilePathAsc(plan.getId());
        List<String> known = items.stream().map(CodeGenChangePlanItem::getFilePath).toList();
        List<String> unknown = new ArrayList<>();
        for (String path : keepPaths) {
            if (!known.contains(path)) {
                unknown.add(path);
            }
        }
        if (!unknown.isEmpty()) {
            // 点名拒绝，不静默忽略：被忽略的那个文件在生成时会被当成"计划外"丢掉，
            // 而用户以为自己保留过它。
            throw BusinessException.badRequest("这些文件不在这份改动计划里，无法按它们确认："
                    + String.join("、", unknown) + "。请刷新计划后重新勾选。");
        }

        Instant now = Instant.now();
        // ② 抢占 + 勾选态，在**一个独立事务**里一起提交：只有仍是 PENDING 才跃迁，
        //    0 行 = 别人先确认/已放弃 → 不生成。分开两个事务会出现"状态已确认但没有保留清单"的中间态，
        //    而生成恰恰读清单。
        Integer won = transitionTx.execute(status -> {
            int rows = planRepository.markConfirmed(plan.getId(), CodeGenChangePlan.PENDING,
                    CodeGenChangePlan.CONFIRMED, com.bank.aird.common.JsonUtil.toJson(keepPaths),
                    operatorName, now);
            if (rows > 0) {
                itemRepository.applyKeep(plan.getId(), keepPaths);
            }
            return rows;
        });
        if (won == null || won == 0) {
            log.info("改动计划确认被并发抢占或已非待确认态，本次不生成：planId={}", plan.getId());
            return toVO(requirePlan(plan.getId()));
        }
        auditLogService.logRequiresNew(plan.getTaskId() == null ? null : requirementIdOf(plan.getTaskId()),
                operatorId, operatorName, "CODEGEN_CHANGE_PLAN_CONFIRMED",
                CodeGenStatus.PLAN_PENDING.name(), CodeGenStatus.PLAN_CONFIRMED.name(),
                Map.of("taskId", String.valueOf(plan.getTaskId()),
                        "planId", String.valueOf(plan.getId()),
                        "keepCount", String.valueOf(keepPaths.size()),
                        "totalCount", String.valueOf(known.size()),
                        "reason", request == null || request.reason() == null ? "" : request.reason()));

        // ④ 真实生成（内部重新取锁）。这里不加事务：它含四次外部 HTTP + 模型调用。
        CodeGenTask task = coordinator.continueWithConfirmedPlan(plan.getTaskId(), keepPaths,
                operatorId, operatorName);
        log.info("改动计划已确认并生成：planId={} taskId={} keep={} 结果状态={}",
                plan.getId(), task.getId(), keepPaths.size(), task.getStatus());
        return toVO(requirePlan(plan.getId()));
    }

    /**
     * 放弃计划：任务置 {@code TERMINATED}，<b>不调任何模型</b>。
     *
     * <p>文案要让人一眼看出这是"人主动放弃"，不是"生成失败"——两者的下一步动作完全不同。</p>
     */
    public ChangePlanVO abandon(Long changePlanId, Long operatorId, String operatorName) {
        CodeGenChangePlan plan = requirePlan(changePlanId);
        Instant now = Instant.now();
        Integer won = transitionTx.execute(status -> planRepository.markAbandoned(plan.getId(),
                CodeGenChangePlan.PENDING, CodeGenChangePlan.ABANDONED, now));
        if (won == null || won == 0) {
            log.info("改动计划放弃被并发抢占或已非待确认态：planId={}", plan.getId());
            return toVO(requirePlan(plan.getId()));
        }
        CodeGenTask task = taskRepository.findById(plan.getTaskId()).orElse(null);
        if (task != null) {
            transitionTx.executeWithoutResult(status -> {
                task.setStatus(CodeGenStatus.TERMINATED);
                task.setUpdatedAt(Instant.now());
                taskRepository.save(task);
            });
            auditLogService.logRequiresNew(task.getRequirementId(), operatorId, operatorName,
                    "CODEGEN_CHANGE_PLAN_ABANDONED", CodeGenStatus.PLAN_PENDING.name(),
                    CodeGenStatus.TERMINATED.name(),
                    Map.of("taskId", String.valueOf(task.getId()),
                            "planId", String.valueOf(plan.getId())));
        }
        return toVO(requirePlan(plan.getId()));
    }

    // ---------- 内部 ----------

    private CodeGenChangePlan requirePlan(Long changePlanId) {
        if (changePlanId == null) {
            throw BusinessException.notFound("改动计划不存在: null");
        }
        return planRepository.findById(changePlanId)
                .orElseThrow(() -> BusinessException.notFound("改动计划不存在: " + changePlanId));
    }

    private Long requirementIdOf(Long taskId) {
        return taskRepository.findById(taskId).map(CodeGenTask::getRequirementId).orElse(null);
    }

    private ChangePlanVO toVO(CodeGenChangePlan plan) {
        List<ChangePlanVO.Item> items = itemRepository
                .findByPlanIdOrderByFilePathAsc(plan.getId()).stream()
                .map(i -> new ChangePlanVO.Item(i.getFilePath(), i.getIntent(), i.getStoryId(),
                        i.getChangeType(), Boolean.TRUE.equals(i.getKept())))
                .toList();
        return new ChangePlanVO(plan.getId(), plan.getTaskId(), plan.getStatus(), items,
                plan.getExtraDiscarded(), plan.getModelName(), plan.getConfirmedBy(),
                plan.getConfirmedAt(), plan.getCreatedAt());
    }

    /** 路径归一：去首尾空格、丢空白、去重（保持原顺序）——与合并层、重做服务同一口径。 */
    private static List<String> normalize(List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        for (String path : paths) {
            if (path != null && !path.isBlank()) {
                ordered.add(path.trim());
            }
        }
        return List.copyOf(ordered);
    }
}
