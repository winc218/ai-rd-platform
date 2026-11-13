package com.bank.aird.ai;

import java.util.concurrent.ThreadLocalRandom;

/**
 * L1 网络级重试策略（方案 §10）：退避 {@code 1s → 2s → 4s}（上限 8s）+ 0~30% 抖动；
 * {@code 429} 优先读 {@code Retry-After}（秒或 HTTP-date，后者由调用方转成秒后传入）。
 *
 * <p><b>为什么单独一个类</b>：重试次数必须可配（{@code ModelConfig.maxRetries}），且要能被
 * 单测直接验证"该重试的会重试、不该重试的一次都不重试"——埋在客户端里就只能端到端测。</p>
 *
 * <p><b>默认不重试</b>的错误：鉴权失败（401/403）、模型不存在（404）、参数错（400）、
 * 输出被截断（{@code finish_reason=length}）——重试这些只是把同一个错误再跑一遍，还烧钱。</p>
 */
public class AiRetryPolicy {

    /** 退避基数（毫秒）。 */
    private static final long BASE_BACKOFF_MS = 1000L;
    /** 单次退避上限（毫秒）。 */
    private static final long MAX_BACKOFF_MS = 8000L;
    /** 抖动上限（30%）。 */
    private static final double JITTER_RATIO = 0.30;

    private final int maxRetries;
    /** 测试用：设为 true 时退避不真睡（避免单测变慢）。 */
    private final boolean skipSleep;

    public AiRetryPolicy(int maxRetries) {
        this(maxRetries, false);
    }

    public AiRetryPolicy(int maxRetries, boolean skipSleep) {
        this.maxRetries = Math.max(0, maxRetries);
        this.skipSleep = skipSleep;
    }

    public int maxRetries() {
        return maxRetries;
    }

    /** 该错误码是否值得重试。 */
    public static boolean isRetryable(AiErrorCode code) {
        return switch (code) {
            case AI_RATE_LIMIT, AI_UPSTREAM_5XX, AI_CONNECT, AI_TIMEOUT -> true;
            case AI_AUTH, AI_MODEL_NOT_FOUND, AI_BAD_REQUEST,
                 AI_OUTPUT_INVALID, AI_OUTPUT_TRUNCATED, AI_SKILL_MISSING, AI_UNKNOWN -> false;
        };
    }

    /**
     * 第 {@code attempt} 次重试（1 起）前的等待毫秒数。
     *
     * @param attempt        第几次重试（1 = 第一次重试）
     * @param retryAfterSecs 上游给的 Retry-After（秒，可空）
     */
    public long backoffMs(int attempt, Long retryAfterSecs) {
        if (retryAfterSecs != null && retryAfterSecs >= 0) {
            // 上游明确让等多久就等多久，但同样封顶，避免被一个异常大的值卡死线程
            return Math.min(retryAfterSecs * 1000L, MAX_BACKOFF_MS);
        }
        long base = Math.min(BASE_BACKOFF_MS << Math.max(0, attempt - 1), MAX_BACKOFF_MS);
        long jitter = (long) (base * JITTER_RATIO * ThreadLocalRandom.current().nextDouble());
        return base + jitter;
    }

    /** 执行等待（测试下跳过）。 */
    public void pause(int attempt, Long retryAfterSecs) throws InterruptedException {
        if (skipSleep) {
            return;
        }
        long ms = backoffMs(attempt, retryAfterSecs);
        if (ms > 0) {
            Thread.sleep(ms);
        }
    }
}
