package com.bank.aird.service;

import com.bank.aird.entity.GenerationTask;
import com.bank.aird.enums.GenerationState;
import com.bank.aird.repository.GenerationTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 悬挂生成任务回收：进程重启时，把超时仍处于 {@code RUNNING} 的任务置 {@code FAILED}。
 *
 * <p>为什么需要：{@code GenerationOrchestrator.runAsync} 在独立线程池执行，进程被杀后任务会永久停在
 * {@code RUNNING}，前端轮询将永远 {@code running=true}、{@code generation-status/retry} 也会被判为
 * 「该阶段已有进行中任务」而无法恢复。此处按「超过阈值（默认 10 分钟）」判定为进程重启遗留，
 * 标记失败并给出可辨识原因，由用户重试生成<b>新</b>任务（不引入 scheduler 依赖，系统设计 §7.4）。</p>
 */
@Component
@Order(20)
public class GenerationTaskRecovery implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(GenerationTaskRecovery.class);

    private final GenerationTaskRepository generationTaskRepository;

    /** 悬挂阈值（分钟）：超过该时长仍 RUNNING → 视为进程重启遗留。 */
    @Value("${app.generation.stale-minutes:10}")
    private long staleMinutes = 10L;

    public GenerationTaskRecovery(GenerationTaskRepository generationTaskRepository) {
        this.generationTaskRepository = generationTaskRepository;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Instant threshold = Instant.now().minus(Duration.ofMinutes(staleMinutes));
        List<GenerationTask> stale = generationTaskRepository
                .findByStateAndStartedAtBefore(GenerationState.RUNNING, threshold);
        if (stale.isEmpty()) {
            return;
        }
        for (GenerationTask task : stale) {
            task.markFailed("进程重启导致生成中断（悬挂超过 " + staleMinutes + " 分钟），请重试");
            generationTaskRepository.save(task);
        }
        log.warn("[generation] 回收悬挂生成任务 {} 条（超过 {} 分钟仍 RUNNING）", stale.size(), staleMinutes);
    }
}
