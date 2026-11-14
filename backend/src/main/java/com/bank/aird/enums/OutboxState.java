package com.bank.aird.enums;

/**
 * 发布 outbox 的状态（{@code codegen_publish_outbox.state}）。
 *
 * <p><b>状态的意义在于「谁也不知道」这一类必须能被表达出来</b>。只用
 * 「成功 / 失败」两个值时，进程在 HTTP 中途崩掉就只能二选一，而两种猜法都会骗人：
 * 猜成功 → 代码可能根本没进仓库却显示已推送；猜失败 → 可能已经提交了，重试会造出重复提交。
 * 所以有 {@link #SENDING} 与 {@link #UNKNOWN}：它们如实表示「打出去了，结果不知道」。</p>
 */
public enum OutboxState {
    /** 已开单，尚未开始打网络。 */
    PENDING("待提交"),
    /**
     * 已提交事务 2 并开始打网络。
     *
     * <p><b>这一行必须先落地再发 HTTP</b>：它是「可能已经提交了」的唯一凭据。
     * 进程崩溃后留下的 SENDING 会被恢复任务接管，去仓库回查真相。</p>
     */
    SENDING("提交中（结果未知）"),
    /** 已确认提交：拿到了 commit id。 */
    COMMITTED("已提交"),
    /** 可重试失败：网络异常 / 超时 / 5xx / 429。带 {@code next_retry_at}。 */
    FAILED_RETRYABLE("失败可重试"),
    /** 终态失败：401/403 凭据问题、400 文件冲突或路径非法。不自动重试。 */
    FAILED_TERMINAL("失败需人工处理"),
    /**
     * 回查后仍无法判定：分支既不是空的、也和预期不完全一致。
     *
     * <p>与 {@link #SENDING} 的区别：SENDING 是「还没去查」，UNKNOWN 是「查过了，
     * 但看着像被人动过」。这个区别决定用户看到的是「正在核对」还是「请人工核对」。</p>
     */
    UNKNOWN("状态存疑");

    private final String label;

    OutboxState(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    /** 是否还能被恢复任务接管（终态与已完成的不再处理）。 */
    public boolean isRecoverable() {
        return RECOVERABLE.contains(this);
    }

    /**
     * 「还能被接管」的状态集合——<b>唯一的一份定义</b>。
     *
     * <p>这个集合原本被写了三遍：仓储的 {@code claimForRecovery}、服务的 {@code findStale}、
     * 枚举的 {@code isRecoverable}。三份里只要有一份漏了某个状态，那个状态就成了孤岛：
     * 例如 {@code FAILED_RETRYABLE} 曾被 claim 认、却没有查询会返回它——{@code markFailed}
     * 认真算出的 {@code next_retry_at} 没人读，「可重试」变成一句空话。</p>
     *
     * <p>现在查询与认领都以参数形式接收这个集合（JPQL 用 {@code in :states}），
     * 想再写分叉也写不出来。</p>
     */
    public static final java.util.List<OutboxState> RECOVERABLE =
            java.util.List.of(SENDING, UNKNOWN, FAILED_RETRYABLE);

    /**
     * 这次失败之后，<b>代码是否仍可能已经进了仓库</b>。
     *
     * <p>用来决定任务该标「失败」还是标「提交待核对」。区分它们的不是严重程度，而是
     * <b>我们到底知不知道远端发生了什么</b>：网络超时、5xx、429、以及查过之后仍说不清的
     * 状态，都可能对应一次真实的提交；而 401/403/400/404/409 是上游<b>明确拒绝</b>，
     * 不会有东西落地。</p>
     */
    public boolean commitMayHaveLanded() {
        return this != PENDING && this != COMMITTED && this != FAILED_TERMINAL;
    }
}
