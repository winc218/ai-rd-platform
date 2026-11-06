package com.bank.aird.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 生成任务派发器：SYNC / ASYNC 双模（系统设计 §1.3）。
 *
 * <ul>
 *   <li><b>SYNC</b>（test profile）：在调用方事务内<b>内联</b>执行，与改造前行为逐字一致。
 *       这是保护 218 个既有测试的关键——{@code @Transactional} 测试里事务永不提交，
 *       {@code afterCommit} 不会触发，若测试跑在 ASYNC 下生成永不发生，断言会大面积
 *       静默通过（假绿），比报错更危险。</li>
 *   <li><b>ASYNC</b>（dev/prod）：注册 {@link TransactionSynchronization#afterCommit()}，
 *       在打回事务提交后投递到 {@code aiExecutor}，独立事务执行。这样「*_GENERATING」
 *       状态真实可见、可轮询，也避免长事务锁 {@code requirement} 行。</li>
 * </ul>
 */
@Service
public class GenerationDispatcher {

    private static final Logger log = LoggerFactory.getLogger(GenerationDispatcher.class);

    private final GenerationOrchestrator orchestrator;

    @Value("${app.generation.dispatch:ASYNC}")
    private String dispatchMode = "ASYNC";

    public GenerationDispatcher(GenerationOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    /** 当前派发模式（ASYNC / SYNC），供状态查询与排障展示。 */
    public String mode() {
        return isSync() ? "SYNC" : "ASYNC";
    }

    private boolean isSync() {
        return "SYNC".equalsIgnoreCase(dispatchMode == null ? "" : dispatchMode.trim());
    }

    /**
     * 派发一次生成任务。
     *
     * @param taskId 已落库（PENDING）的生成任务 ID
     * @param ctx    生成上下文
     */
    public void dispatch(Long taskId, GenerationContext ctx) {
        if (taskId == null || ctx == null) {
            throw new IllegalArgumentException("派发生成任务缺少 taskId 或上下文");
        }
        if (isSync()) {
            log.info("[generation] SYNC 内联执行 taskId={} stage={}", taskId, ctx.stage());
            orchestrator.run(taskId, ctx);
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    submit(taskId, ctx);
                }

                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        // 打回事务回滚：任务单与打回记录一并消失，无需生成，也不留悬挂任务
                        log.warn("[generation] 事务未提交(status={})，放弃派发 taskId={}", status, taskId);
                    }
                }
            });
            return;
        }
        // 无事务上下文（例如运维手工触发 / 任务恢复）：直接异步提交
        submit(taskId, ctx);
    }

    private void submit(Long taskId, GenerationContext ctx) {
        try {
            orchestrator.runAsync(taskId, ctx);
        } catch (RuntimeException ex) {
            // 提交阶段失败（线程池拒绝等）：不吞掉，交由调用方/日志暴露
            log.error("[generation] 异步派发失败 taskId={} stage={}", taskId, ctx.stage(), ex);
            throw ex;
        }
    }
}
