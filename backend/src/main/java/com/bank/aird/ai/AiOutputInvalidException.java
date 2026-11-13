package com.bank.aird.ai;

import com.bank.aird.common.BusinessException;

/**
 * AI 输出无法解析为约定结构（L5 未收敛）→ HTTP 502。
 *
 * <p>与 {@link AiUnavailableException} 的区别：上游跑通了，但产物不可用。
 * 真实模式下这属于 <b>fail-closed</b>：调用方不得沿用解析前的旧对象假装成功（B2）。</p>
 */
public class AiOutputInvalidException extends BusinessException {

    public AiOutputInvalidException(String message) {
        super(502, message);
    }
}
