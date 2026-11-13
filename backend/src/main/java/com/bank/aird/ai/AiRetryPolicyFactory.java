package com.bank.aird.ai;

import com.bank.aird.entity.ModelConfig;
import org.springframework.stereotype.Component;

/**
 * {@link AiRetryPolicy} 工厂：重试次数取 {@code ModelConfig.maxRetries}（默认 2）。
 *
 * <p>单独一个 Bean 而不是 {@code new}：单测里可以替换成"不真睡"的策略，避免用例因退避等待变慢。</p>
 */
@Component
public class AiRetryPolicyFactory {

    /** 默认最大重试次数（与 {@code ModelConfig.maxRetries} 的默认值一致）。 */
    private static final int DEFAULT_MAX_RETRIES = 2;

    public AiRetryPolicy forConfig(ModelConfig cfg) {
        int max = (cfg == null || cfg.getMaxRetries() == null) ? DEFAULT_MAX_RETRIES : cfg.getMaxRetries();
        return new AiRetryPolicy(max);
    }

    /** 测试用：指定次数且不真睡。 */
    public AiRetryPolicy forTesting(int maxRetries) {
        return new AiRetryPolicy(maxRetries, true);
    }
}
