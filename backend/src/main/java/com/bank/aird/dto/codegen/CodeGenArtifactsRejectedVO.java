package com.bank.aird.dto.codegen;

import java.util.List;

/**
 * 一批被路径闸门打回的文件明细——<b>只读回查</b>用的视图。
 *
 * <p><b>为什么这批明细必须能被查回来</b>：闸门阻断时页面上只有一句
 * 「模型产出 N 个文件，其中 M 个无法安全提交」。这句话告诉了用户「出事了」，
 * 但没告诉他「是哪几个文件」。而这两种情况的处置完全不同：</p>
 * <ul>
 *   <li>模型真的产出了 {@code unknown-0}、{@code ../../etc/passwd} 这种东西 → 是模型的问题，让它重试；</li>
 *   <li>模型产出了合法路径，但两个故事写了同一个公共类 → 是平台「逐故事独立生成、彼此不知道」
 *       的结构问题，要修的是合并规则，不是闸门。</li>
 * </ul>
 * <p>没有明细，这两者在外部观察者眼里一模一样，讨论只能靠猜。</p>
 *
 * <p><b>{@code recorded} 为什么必须存在</b>：这一列是后加的，之前失败的任务没有明细。
 * 若那时返回空列表，读的人会以为「确认没有文件被拒」——把「不知道」说成了「没有」。
 * 因此 {@code recorded=false} 时 {@code totalFiles} 也是 {@code null}，一个数都不编。</p>
 *
 * @param taskId     任务 id
 * @param recorded   这次失败有没有记下明细。历史任务为 {@code false}
 * @param totalFiles 模型一共产出了几个文件；未记录时为 {@code null}
 * @param skillRunId 执行留痕 id（失败时就会写，历史任务也有值），用户据此回查模型原文
 * @param rejected   被拒文件与理由，按模型产出的原始顺序；未记录时为空列表
 */
public record CodeGenArtifactsRejectedVO(
        Long taskId,
        boolean recorded,
        Integer totalFiles,
        Long skillRunId,
        List<RejectedFileVO> rejected
) {

    /**
     * 一个被拒文件。
     *
     * @param rawPath 模型给的原始路径，<b>原样保留</b>（不 trim、不归一）——
     *                用户要认出的是模型到底写了什么，归一后的形态可能反而认不出
     * @param reason  中文理由，直接上页面。说清「为什么这条不能提交」，不是「不合格」
     */
    public record RejectedFileVO(String rawPath, String reason) {
    }

    /** 未记录明细：只给得出任务行上已有的东西，其余一律不编。 */
    public static CodeGenArtifactsRejectedVO notRecorded(Long taskId, Long skillRunId) {
        return new CodeGenArtifactsRejectedVO(taskId, false, null, skillRunId, List.of());
    }
}
