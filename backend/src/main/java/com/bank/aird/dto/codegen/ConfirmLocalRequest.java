package com.bank.aird.dto.codegen;

/**
 * 模式B 手动确认请求（对齐 07 §9.5 接口 35）。
 *
 * <p>用户声明"本地已 push"<b>仅推进到 VERIFYING</b>，绝不放行（放行唯一依据 = GitLab 回查通过）。</p>
 */
public record ConfirmLocalRequest(String branchName, String comment) {
}
