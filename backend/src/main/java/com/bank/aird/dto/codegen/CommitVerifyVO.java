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
 * @param verifiedNow  <b>这一次调用里平台是否真的逐文件比了内容哈希</b>。
 *                     {@code false} 表示这只是幂等回执——那条 outbox 早就被认领过，
 *                     平台<b>没有</b>重新核对分支现状。想知道分支<b>此刻</b>是什么样，
 *                     看 {@code GET /code-gen/tasks/{id}/outbox}。
 */
public record CommitVerifyVO(String outcome, String outcomeLabel, boolean verifiedNow) {

    /**
     * 保留两参构造，避免既有调用点（含测试）因为多了个只用来说明「有没有真查」的字段而改签名。
     *
     * <p>默认 {@code false}：<b>说不清有没有查的时候，一律声称没查</b>。
     * 反过来的默认值会给出一句平台无法担保的承诺。</p>
     */
    public CommitVerifyVO(String outcome, String outcomeLabel) {
        this(outcome, outcomeLabel, false);
    }
}
