package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.CodeGenConcurrencyConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 代码生成并发控制（对齐 07 §7 / §7.1 / §7.2）。
 *
 * <p>Redis 分布式锁 {@code repo:codegen:lock:{reqCode}}（{@code SET NX EX} + 看门狗续期）；
 * 活跃计数 ≤ {@code app.codegen.max-concurrency}（#42 默认 {@code min(CPU/2, 4)}）。
 * <b>超限 429、同需求重入 409；不同需求不互斥</b>。</p>
 *
 * <p>锁后端：{@code app.codegen.lock-store=redis} 走 Redis（<b>生产必配</b>，对齐 07 §7.1 按 reqCode 的
 * Redis 分布式锁）；默认 {@code memory} 本地降级（开发/测试）。<b>多实例生产下 memory 非分布式锁、不保证互斥，
 * 必须显式配置 {@code app.codegen.lock-store=redis}</b>。
 * {@code app.codegen.max-concurrency<=0} 时按 {@code min(CPU/2, 4)} 动态取默认。</p>
 */
@Service
public class CodeGenConcurrencyService {

    private static final Logger log = LoggerFactory.getLogger(CodeGenConcurrencyService.class);
    public static final String LOCK_PREFIX = "repo:codegen:lock:";
    private static final String ACTIVE_KEY = "codegen:active-count";

    /** 锁持有句柄。 */
    public record LockHandle(String lockKey, String token, String workspacePath) {
    }

    private final CodeGenConcurrencyConfig config;
    private final ObjectProvider<StringRedisTemplate> redisProvider;

    @Value("${app.codegen.lock-store:memory}")
    private String lockStore;

    /** 内存锁表（本地降级）。 */
    private final Map<String, LockEntry> memoryLocks = new ConcurrentHashMap<>();
    private final AtomicInteger memoryActive = new AtomicInteger(0);
    private final ScheduledExecutorService watchdog =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "codegen-lock-watchdog");
                t.setDaemon(true);
                return t;
            });
    private final Map<String, ScheduledFuture<?>> renewals = new ConcurrentHashMap<>();

    public CodeGenConcurrencyService(CodeGenConcurrencyConfig config,
                                     ObjectProvider<StringRedisTemplate> redisProvider) {
        this.config = config;
        this.redisProvider = redisProvider;
    }

    /** 有效最大并发数（#42：min(CPU/2, 4)）。 */
    public int effectiveMaxConcurrency() {
        int configured = config.getMaxConcurrency();
        if (configured > 0) {
            return configured;
        }
        return Math.max(1, Math.min(Runtime.getRuntime().availableProcessors() / 2, 4));
    }

    public int activeCount() {
        if (useRedis()) {
            String v = redis().opsForValue().get(ACTIVE_KEY);
            return v == null ? 0 : Integer.parseInt(v);
        }
        return memoryActive.get();
    }

    /** 获取锁 + 工作区（{@code {planCode}/{reqCode}}）。超限 429；同需求重入 409。 */
    public LockHandle acquire(String planCode, String reqCode) {
        if (reqCode == null || reqCode.isBlank()) {
            throw new BusinessException(400, "reqCode 不能为空");
        }
        String lockKey = LOCK_PREFIX + reqCode;
        String workspacePath = workspace(planCode, reqCode);
        String token = UUID.randomUUID().toString();

        // ① 并发度校验（先占位，失败回滚）
        int active = incrementActive();
        int max = effectiveMaxConcurrency();
        if (active > max) {
            decrementActive();
            throw new BusinessException(429, "超出最大并发代码生成数（" + max + "），请稍后重试或排队等待");
        }
        // ② 需求级锁（SET NX EX）：同需求重入 → 409
        if (!tryLock(lockKey, token)) {
            decrementActive();
            throw BusinessException.conflict("该需求代码生成进行中（锁 " + lockKey + "），请勿重复提交");
        }
        startWatchdog(lockKey, token);
        return new LockHandle(lockKey, token, workspacePath);
    }

    /** 释放锁 + 释放并发占位。 */
    public void release(LockHandle handle) {
        if (handle == null) {
            return;
        }
        stopWatchdog(handle.lockKey());
        releaseLock(handle.lockKey(), handle.token());
        decrementActive();
    }

    /** 当前是否被锁定（运维/测试用）。 */
    public boolean isLocked(String reqCode) {
        String key = LOCK_PREFIX + reqCode;
        if (useRedis()) {
            return Boolean.TRUE.equals(redis().hasKey(key));
        }
        LockEntry e = memoryLocks.get(key);
        return e != null && e.expireAt.isAfter(Instant.now());
    }

    // ---------- 内部：工作区 ----------

    private String workspace(String planCode, String reqCode) {
        String plan = (planCode == null || planCode.isBlank()) ? "default" : planCode.trim();
        return plan + "/" + reqCode.trim();
    }

    // ---------- 内部：锁 ----------

    private boolean tryLock(String key, String token) {
        int ttl = ttlSeconds();
        if (useRedis()) {
            Boolean ok = redis().opsForValue().setIfAbsent(key, token, Duration.ofSeconds(ttl));
            return Boolean.TRUE.equals(ok);
        }
        synchronized (memoryLocks) {
            LockEntry e = memoryLocks.get(key);
            if (e != null && e.expireAt.isAfter(Instant.now())) {
                return false;
            }
            memoryLocks.put(key, new LockEntry(token, Instant.now().plusSeconds(ttl)));
            return true;
        }
    }

    private void releaseLock(String key, String token) {
        if (useRedis()) {
            String cur = redis().opsForValue().get(key);
            if (cur != null && cur.equals(token)) {
                redis().delete(key);
            }
            return;
        }
        synchronized (memoryLocks) {
            LockEntry e = memoryLocks.get(key);
            if (e != null && e.token.equals(token)) {
                memoryLocks.remove(key);
            }
        }
    }

    private void renew(String key, String token) {
        int ttl = ttlSeconds();
        if (useRedis()) {
            String cur = redis().opsForValue().get(key);
            if (cur != null && cur.equals(token)) {
                redis().expire(key, Duration.ofSeconds(ttl));
            }
            return;
        }
        synchronized (memoryLocks) {
            LockEntry e = memoryLocks.get(key);
            if (e != null && e.token.equals(token)) {
                memoryLocks.put(key, new LockEntry(token, Instant.now().plusSeconds(ttl)));
            }
        }
    }

    private void startWatchdog(String key, String token) {
        long period = Math.max(ttlSeconds() / 3, 5);
        ScheduledFuture<?> future = watchdog.scheduleAtFixedRate(
                () -> renew(key, token), period, period, TimeUnit.SECONDS);
        renewals.put(key, future);
    }

    private void stopWatchdog(String key) {
        ScheduledFuture<?> f = renewals.remove(key);
        if (f != null) {
            f.cancel(false);
        }
    }

    // ---------- 内部：计数 ----------

    private int incrementActive() {
        if (useRedis()) {
            Long v = redis().opsForValue().increment(ACTIVE_KEY);
            return v == null ? 1 : v.intValue();
        }
        return memoryActive.incrementAndGet();
    }

    private void decrementActive() {
        if (useRedis()) {
            Long v = redis().opsForValue().decrement(ACTIVE_KEY);
            if (v != null && v < 0) {
                redis().opsForValue().set(ACTIVE_KEY, "0");
            }
            return;
        }
        memoryActive.updateAndGet(v -> v > 0 ? v - 1 : 0);
    }

    private int ttlSeconds() {
        return config.getLockTtlSeconds() > 0 ? config.getLockTtlSeconds() : 1800;
    }

    private boolean useRedis() {
        if (!"redis".equalsIgnoreCase(lockStore)) {
            return false;
        }
        try {
            return redisProvider.getIfAvailable() != null;
        } catch (Exception e) {
            log.warn("Redis 不可用，锁降级为本地内存：{}", e.getMessage());
            return false;
        }
    }

    private StringRedisTemplate redis() {
        StringRedisTemplate t = redisProvider.getIfAvailable();
        if (t == null) {
            throw new BusinessException(500, "Redis 锁后端不可用");
        }
        return t;
    }

    /** 内存锁条目。 */
    private record LockEntry(String token, Instant expireAt) {
    }
}
