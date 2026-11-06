package com.bank.aird.dto.claim;

/**
 * 认领异常处置请求（对齐 07 §21.4 接口 59）。
 *
 * @param action  {@code REWAIT}（处置后重新等待）/ {@code TERMINATE}（终止）
 * @param comment 处置说明（留痕）
 */
public record ClaimExceptionDisposeRequest(String action, String comment) {
}
