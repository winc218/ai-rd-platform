package com.bank.aird.ai;

/**
 * AI 调用模式（后端唯一裁决，前端只读，不得自行推断）。
 */
public enum AiMode {
    /** 内置 Mock 网关：确定性拟真产出，不发起任何网络调用。 */
    MOCK,
    /** 真实模型：走 OpenAI 兼容协议 {@code POST /chat/completions}。 */
    REAL
}
