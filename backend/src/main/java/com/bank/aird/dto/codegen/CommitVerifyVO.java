package com.bank.aird.dto.codegen;

/**
 * 「核对提交」的返回体。
 *
 * <p>只回结论，不回「成功/失败」两个字的布尔值：这次核对有四种结论
 * （已认领 / 内容不符 / 提交未落地 / 无可核对记录），把它们压成 true/false
 * 会让前端只能显示「核对失败」，而用户真正需要知道的是「我该不该重试」。</p>
 *
 * @param outcome      机器可读的结论（{@code RecoveryOutcome} 枚举名）
 * @param outcomeLabel 中文结论，直接展示
 */
public record CommitVerifyVO(String outcome, String outcomeLabel) {
}
