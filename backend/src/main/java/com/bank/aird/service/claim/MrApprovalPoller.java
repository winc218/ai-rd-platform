package com.bank.aird.service.claim;

import com.bank.aird.config.CacheService;
import com.bank.aird.config.ClaimConfig;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.repository.CodeGenTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * approve 状态感知的<b>定时轮询兜底</b>（对齐 07 §18.4 / §16.7.2）。
 *
 * <p>只扫 {@code claimStatus=WAIT_APPROVE} 的任务；<b>指数退避</b>（1×→2×→4×，上限
 * {@code app.claim.poll-backoff-max-seconds}，默认 1 小时）；<b>令牌桶限流</b>
 * （每轮最多 {@code app.claim.poll-batch-size} 次 API 调用，Redis/内存缓存计数）。</p>
 *
 * <p>开关：{@code app.claim.poll-enabled}（默认 true）；间隔：{@code app.claim.poll-interval-minutes}（默认 10）。</p>
 */
@Component
public class MrApprovalPoller {

    private static final Logger log = LoggerFactory.getLogger(MrApprovalPoller.class);

    /** 令牌桶键前缀（按分钟桶）。 */
    private static final String TOKEN_KEY_PREFIX = "claim:poll:token:";
    /** 每任务下次可轮询时间键前缀。 */
    private static final String NEXT_KEY_PREFIX = "claim:poll:next:";
    /** 每任务轮询尝试次数键前缀（计算退避）。 */
    private static final String ATTEMPT_KEY_PREFIX = "claim:poll:attempt:";

    private final CodeGenTaskRepository codeGenTaskRepository;
    private final CodeGenClaimService codeGenClaimService;
    private final ClaimConfig claimConfig;
    private final CacheService cacheService;

    public MrApprovalPoller(CodeGenTaskRepository codeGenTaskRepository,
                            CodeGenClaimService codeGenClaimService,
                            ClaimConfig claimConfig,
                            CacheService cacheService) {
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.codeGenClaimService = codeGenClaimService;
        this.claimConfig = claimConfig;
        this.cacheService = cacheService;
    }

    /**
     * 定时轮询（兜底通道）。间隔取自 {@link ClaimConfig#pollIntervalMs()}（源键
     * {@code app.claim.poll-interval-minutes}，默认 10 分钟 → 换算为毫秒），
     * 保证运维修改 yml 后真实生效（P2-1）；启动延迟 {@code app.claim.poll-initial-delay-ms}，避免启动即打 GitLab。
     */
    @Scheduled(
            initialDelayString = "${app.claim.poll-initial-delay-ms:60000}",
            fixedDelayString = "#{@claimConfig.pollIntervalMs()}")
    public void poll() {
        try {
            if (!claimConfig.isPollEnabled()) {
                return;
            }
            List<CodeGenTask> waiting = codeGenTaskRepository.findByClaimStatus(ClaimStatus.WAIT_APPROVE);
            if (waiting.isEmpty()) {
                return;
            }
            long now = System.currentTimeMillis();
            int budget = Math.max(1, claimConfig.getPollBatchSize());
            int polled = 0;
            for (CodeGenTask task : waiting) {
                if (polled >= budget) {
                    log.debug("轮询令牌桶已达上限 {}，本轮提前结束", budget);
                    break;
                }
                if (task.getMrIid() == null || task.getMrIid().isBlank()) {
                    continue;
                }
                if (!isDue(task.getId(), now)) {
                    continue;
                }
                if (!acquireToken(now)) {
                    log.debug("轮询令牌桶耗尽，本轮提前结束");
                    break;
                }
                polled++;
                try {
                    codeGenClaimService.refreshClaim(task.getId(), CodeGenClaimService.SRC_POLLING);
                } catch (Exception e) {
                    log.warn("轮询任务 {} 认领回查失败：{}", task.getId(), e.getMessage());
                }
                scheduleNext(task.getId(), now);
            }
            if (polled > 0) {
                log.info("认领轮询兜底：本轮回查 {} 个待认领任务（共 {} 个）", polled, waiting.size());
            }
        } catch (Exception e) {
            // 定时任务绝不上抛，避免影响调度
            log.error("认领轮询兜底执行异常", e);
        }
    }

    // ---------- 退避 / 限流 ----------

    private boolean isDue(Long taskId, long now) {
        Optional<String> next = cacheService.get(NEXT_KEY_PREFIX + taskId);
        if (next.isEmpty()) {
            return true;
        }
        try {
            return Long.parseLong(next.get()) <= now;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    /** 计算并写入下次可轮询时间（指数退避：1×→2×→4×…，上限后端退避上限）。 */
    private void scheduleNext(Long taskId, long now) {
        int attempt = nextAttempt(taskId);
        long base = claimConfig.pollIntervalMs();
        long maxMs = Math.max(1, claimConfig.getPollBackoffMaxSeconds()) * 1000L;
        long factor = 1L << Math.min(attempt, 20);
        long delay = Math.min(base * factor, maxMs);
        cacheService.put(NEXT_KEY_PREFIX + taskId, String.valueOf(now + delay),
                Duration.ofMillis(delay + 60_000L));
        cacheService.put(ATTEMPT_KEY_PREFIX + taskId, String.valueOf(attempt + 1),
                Duration.ofHours(2));
    }

    private int nextAttempt(Long taskId) {
        return cacheService.get(ATTEMPT_KEY_PREFIX + taskId)
                .map(v -> {
                    try {
                        return Integer.parseInt(v);
                    } catch (NumberFormatException e) {
                        return 0;
                    }
                })
                .orElse(0);
    }

    /** 令牌桶（按分钟桶）：容量 = 每轮批量上限。 */
    private boolean acquireToken(long now) {
        long minuteBucket = now / 60_000L;
        String key = TOKEN_KEY_PREFIX + minuteBucket;
        int capacity = Math.max(1, claimConfig.getPollBatchSize());
        int used = cacheService.get(key).map(v -> {
            try {
                return Integer.parseInt(v);
            } catch (NumberFormatException e) {
                return 0;
            }
        }).orElse(0);
        if (used >= capacity) {
            return false;
        }
        cacheService.put(key, String.valueOf(used + 1), Duration.ofMinutes(2));
        return true;
    }

    /** 任务认领完成后清理退避状态（供测试/维护）。 */
    public void clearBackoff(Long taskId) {
        cacheService.delete(NEXT_KEY_PREFIX + taskId);
        cacheService.delete(ATTEMPT_KEY_PREFIX + taskId);
    }
}
