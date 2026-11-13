package com.bank.aird.ai;

/**
 * AI 上游错误分类（对应方案 §3.3 的错误表；每一类都落到可区分的用户文案）。
 */
public enum AiErrorCode {
    /** 401 / 403：API Key 无效或无权访问。 */
    AI_AUTH,
    /** 404：模型在服务端不存在或未开通。 */
    AI_MODEL_NOT_FOUND,
    /** 400：其它参数/请求被拒。 */
    AI_BAD_REQUEST,
    /** 429：限流（可重试）。 */
    AI_RATE_LIMIT,
    /** 5xx：上游异常（可重试）。 */
    AI_UPSTREAM_5XX,
    /** 连接失败 / DNS / TLS（可重试 1 次）。 */
    AI_CONNECT,
    /** 读超时 / call 超时（可重试 1 次）。 */
    AI_TIMEOUT,
    /** 输出无法解析为约定结构（L5 未收敛）。 */
    AI_OUTPUT_INVALID,
    /** 输出被截断（finish_reason=length），不重试。 */
    AI_OUTPUT_TRUNCATED,
    /** 阶段没有可用的 Skill（409）。 */
    AI_SKILL_MISSING,
    /** 其它未归类异常。 */
    AI_UNKNOWN
}
