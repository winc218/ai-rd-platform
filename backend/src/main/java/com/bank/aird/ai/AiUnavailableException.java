package com.bank.aird.ai;

import com.bank.aird.common.BusinessException;

/**
 * AI 上游不可用（网络/鉴权/限流/5xx/超时）→ HTTP 503，可重试。
 *
 * <p><b>禁止自动回退 Mock</b>（D5）：真实模式失败必须明确报错给用户并给重试入口，
 * 不允许偷偷降级成 Mock 产出，否则「真实生效」的判据全部失效。只有管理员手工把配置
 * 停用/切回 Mock 才算降级。</p>
 */
public class AiUnavailableException extends BusinessException {

    private final AiErrorCode errorCode;
    private final boolean retryable;

    public AiUnavailableException(AiErrorCode errorCode, String message, boolean retryable) {
        super(503, message);
        this.errorCode = errorCode;
        this.retryable = retryable;
    }

    public AiErrorCode getErrorCode() {
        return errorCode;
    }

    public boolean isRetryable() {
        return retryable;
    }
}
