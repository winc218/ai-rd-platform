package com.bank.aird.enums;

/**
 * 自闭环阻断后的人工处置动作：放行（必填原因）/ 重试 / 终止。
 */
public enum BlockActionEnum {
    FORCE_PASS,
    RETRY,
    TERMINATE
}
