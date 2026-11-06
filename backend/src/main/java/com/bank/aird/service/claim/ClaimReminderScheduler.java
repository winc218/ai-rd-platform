package com.bank.aird.service.claim;

import com.bank.aird.config.ClaimConfig;
import com.bank.aird.entity.CodeGenTask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 催办提醒调度（对齐 07 §19.1 / PRD §4M.3）。
 *
 * <p>间隔 {@code app.codegen.claim-remind-interval-hours}（默认 24h）；每轮扫描
 * {@code WAIT_APPROVE} 且等待 ≥ N 天（{@code app.codegen.claim-remind-days}，默认 2）的任务，
 * 逐任务触发 {@link ClaimReminderService#remindAuto}（内部幂等去重）。</p>
 */
@Component
public class ClaimReminderScheduler {

    private static final Logger log = LoggerFactory.getLogger(ClaimReminderScheduler.class);

    private final ClaimReminderService claimReminderService;
    private final ClaimConfig claimConfig;

    public ClaimReminderScheduler(ClaimReminderService claimReminderService, ClaimConfig claimConfig) {
        this.claimReminderService = claimReminderService;
        this.claimConfig = claimConfig;
    }

    /**
     * 定时催办调度。间隔取自 {@link ClaimConfig#remindIntervalMs()}（源键
     * {@code app.claim.remind-interval-hours}，默认 24 小时 → 换算为毫秒），
     * 保证运维修改 yml 后真实生效（P2-1）；启动延迟 {@code app.claim.remind-initial-delay-ms}。
     */
    @Scheduled(
            initialDelayString = "${app.claim.remind-initial-delay-ms:60000}",
            fixedDelayString = "#{@claimConfig.remindIntervalMs()}")
    public void schedule() {
        try {
            if (!claimConfig.isRemindEnabled()) {
                return;
            }
            List<CodeGenTask> due = claimReminderService.dueTasks();
            if (due.isEmpty()) {
                return;
            }
            int reminded = 0;
            for (CodeGenTask task : due) {
                try {
                    claimReminderService.remindAuto(task.getId());
                    reminded++;
                } catch (Exception e) {
                    log.warn("催办任务 {} 失败：{}", task.getId(), e.getMessage());
                }
            }
            log.info("认领催办调度：本轮处理 {} 个超阈值任务（共 {} 个）", reminded, due.size());
        } catch (Exception e) {
            log.error("认领催办调度执行异常", e);
        }
    }
}
