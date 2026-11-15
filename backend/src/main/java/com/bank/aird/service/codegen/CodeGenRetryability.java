package com.bank.aird.service.codegen;

import com.bank.aird.enums.OutboxState;

/**
 * 发布失败分类 → 对外的三态可重试性（{@code CodeGenTaskVO.retryableState} 的取值来源）。
 *
 * <p><b>为什么是三态字符串而不是 boolean</b>：{@code boolean} 只能表达「能重试 / 不能重试」，
 * 而这里真实存在第三种情况——<b>没有 outbox 行</b>（任务从未走到发布环节就失败了）。
 * 那不是「不可重试」，是「这一层没有这个事实」。把它压成 {@code false} 等于让界面说
 * 「不能重试」这句它没有依据的话；压成 {@code true} 则是放行一个未知风险的重试。</p>
 *
 * <p><b>为什么不在这里兜底成 {@link #UNKNOWN}</b>：本方法只回答「已知状态对应哪一档」。
 * 「调用方根本没查」必须是 {@code null}（见 {@code CodeGenTaskVO.of(task, repoName)}），
 * 与「查过、确实没有记录」区分开——两者在界面上一旦一样，这个字段就退化成一个假的默认值，
 * 而伪造一个算得出来的值正是这一整轮在治的病。</p>
 */
public final class CodeGenRetryability {

    /** 可重试：5xx / 429 / 网络类失败，或分类判断不了时按可重试处理（对齐自动侧口径）。 */
    public static final String RETRYABLE = "RETRYABLE";
    /** 终态：401/403/400/404/409——重试一百次也还是同一个结果，必须叫人来。 */
    public static final String TERMINAL = "TERMINAL";
    /** 查过，但没有可用的分类记录（例如任务从未走到发布环节）。 */
    public static final String UNKNOWN = "UNKNOWN";

    private CodeGenRetryability() {
    }

    /**
     * outbox 状态 → 三态可重试性。
     *
     * @param state 该任务最新一条 outbox 的状态；{@code null} = 没有记录（已查过，确实没有）
     * @return {@link #TERMINAL} / {@link #RETRYABLE} / {@link #UNKNOWN}
     */
    public static String stateOf(OutboxState state) {
        if (state == null) {
            return UNKNOWN;
        }
        if (state == OutboxState.FAILED_TERMINAL) {
            return TERMINAL;
        }
        // FAILED_RETRYABLE 之外的状态（PENDING/SENDING/COMMITTED/UNKNOWN）都不是「发布失败」的分类，
        // 它们出现在这里说明任务不是被发布失败挡住的——按可重试处理，与自动侧
        // classifyPublishFailure 的兜底方向一致：标终态会让用户以为已经有人处理过了。
        return RETRYABLE;
    }
}
