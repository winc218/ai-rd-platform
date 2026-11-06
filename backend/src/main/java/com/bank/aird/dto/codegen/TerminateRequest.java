package com.bank.aird.dto.codegen;

/**
 * 终止代码生成任务请求（对齐 07 §9.5 接口 38）。
 */
public record TerminateRequest(String reason) {
}
