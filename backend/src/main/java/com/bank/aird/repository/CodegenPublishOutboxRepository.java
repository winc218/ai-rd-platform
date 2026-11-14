package com.bank.aird.repository;

import com.bank.aird.entity.CodegenPublishOutbox;
import com.bank.aird.enums.OutboxState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 发布 outbox 仓储。
 */
public interface CodegenPublishOutboxRepository extends JpaRepository<CodegenPublishOutbox, Long> {

    /** 某任务的全部 outbox 行（一任务一仓库，正常应只有一行）。 */
    List<CodegenPublishOutbox> findByCodeGenTaskIdOrderByCreatedAtDesc(Long codeGenTaskId);

    Optional<CodegenPublishOutbox> findFirstByCodeGenTaskIdOrderByCreatedAtDesc(Long codeGenTaskId);

    /**
     * 恢复任务扫描：<b>所有</b>还能被接管的行（状态集合由调用方传入
     * {@link com.bank.aird.enums.OutboxState#RECOVERABLE}，只此一份定义）。
     *
     * <p><b>为什么必须覆盖 {@code FAILED_RETRYABLE}</b>：只查 {@code SENDING}/{@code UNKNOWN}
     * 会把它变成孤岛——{@code markFailed} 认真算出了 {@code next_retry_at}
     * （30s×attempt，上限 30 分钟），却没有任何查询读它。一次普通的网络抖动就把这行永久钉死：
     * outbox 写着「可重试」，没人在重试。</p>
     *
     * <p><b>两道闸门管的是两件不同的事，不能合并成一条</b>：</p>
     * <ul>
     *   <li>{@code SENDING}/{@code UNKNOWN}：用 {@code updatedAt < before} 判「是不是还可能在路上」。
     *       刚写进去的那一行，请求可能才发出几十毫秒，此时去查等于自己跟自己抢。</li>
     *   <li>{@code FAILED_RETRYABLE}：用 {@code nextRetryAt <= now} 判「退避到期没有」。
     *       它的失败是<b>已经发生</b>的，不存在「还在路上」，所以不该再被 {@code before} 卡住；
     *       但也不能立刻重查——退避时间是 {@code markFailed} 认真算出来的，
     *       忽略它等于失败后无条件轮询。</li>
     * </ul>
     *
     * <p>{@code nextRetryAt} 为空的可重试行不返回：那是「已确认没落地」的人工重试态
     * （{@code markNotLanded}），自动核对再跑一万次结论都一样。</p>
     *
     * @param states 可接管状态集合（唯一来源 {@code OutboxState.RECOVERABLE}）
     * @param before {@code updatedAt} 早于此值才算「超过阈值没动静」
     * @param now    判定退避是否到期
     */
    @Query("select o from CodegenPublishOutbox o where o.state in :states "
            + "and ((o.state = 'FAILED_RETRYABLE' and o.nextRetryAt is not null and o.nextRetryAt <= :now) "
            + "or (o.state <> 'FAILED_RETRYABLE' and o.updatedAt < :before))")
    List<CodegenPublishOutbox> findRecoverable(@Param("states") Collection<OutboxState> states,
                                               @Param("before") Instant before,
                                               @Param("now") Instant now);

    /**
     * 认领（乐观锁）：只有 {@code attempt} 仍等于读到的值时才成功。
     *
     * <p>用「条件更新 + 影响行数」而不是先查再改：两个恢复线程同时读到同一行时，
     * 只有一条 UPDATE 能命中 {@code attempt = :expectedAttempt}，另一条影响 0 行。</p>
     *
     * <p><b>状态/时间条件必须与 {@link #findRecoverable} 完全一致</b>：查询认哪种、认领认哪种，
     * 两处写法不同就会留下「查得到却认不了」的死角（那正是本次要修的形态：
     * 查询只认两种、认领认三种，第三种永远认不到）。</p>
     *
     * @return 1 表示认领成功，0 表示已被别人先认领
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update CodegenPublishOutbox o set o.attempt = o.attempt + 1, o.updatedAt = :now "
            + "where o.id = :id and o.attempt = :expectedAttempt and o.state in :states "
            + "and ((o.state = 'FAILED_RETRYABLE' and o.nextRetryAt is not null and o.nextRetryAt <= :now) "
            + "or (o.state <> 'FAILED_RETRYABLE' and o.updatedAt < :before))")
    int claimForRecovery(@Param("id") Long id,
                         @Param("expectedAttempt") int expectedAttempt,
                         @Param("states") Collection<OutboxState> states,
                         @Param("before") Instant before,
                         @Param("now") Instant now);

    /**
     * 待补建 MR 的行：<b>代码已确认进仓，但 MR 还没建</b>。
     *
     * <p>条件是 {@code state = COMMITTED} 且 {@code step ∈ (COMMITTED, MR_PENDING)}。
     * 为什么两个 step 都算：{@code COMMITTED} 是「刚标记提交成功，还没来得及进 MR 阶段」
     * （进程在这一步崩溃就停在这），{@code MR_PENDING} 是「MR 的 HTTP 已经可能发出去了」。
     * 两者的正确处理都是「先去查一次有没有 MR」，而不是重投代码。</p>
     *
     * <p>{@code MR_CREATED} 必须排除在外：那样一次扫描会把已经做完的行当成没做完，
     * 往仓库里灌重复 MR。<b>区分「做完了」只能看 step，不能看 state</b>——
     * 走完全程的行 state 仍然是 COMMITTED。</p>
     */
    @Query("select o from CodegenPublishOutbox o where o.state = 'COMMITTED' "
            + "and o.step in ('COMMITTED', 'MR_PENDING') and o.updatedAt < :before")
    List<CodegenPublishOutbox> findMrPendingStale(@Param("before") Instant before);

    /**
     * 认领一行用于补建 MR（乐观锁，同 {@link #claimForRecovery}）。
     *
     * <p>条件里带 {@code step in ('COMMITTED','MR_PENDING')}：两个线程同时读到同一行时，
     * 只有一条 UPDATE 命中，另一条影响 0 行——补建 MR 本身不是幂等的（上游会造出第二个 MR）。</p>
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update CodegenPublishOutbox o set o.attempt = o.attempt + 1, o.updatedAt = :now "
            + "where o.id = :id and o.attempt = :expectedAttempt and o.state = 'COMMITTED' "
            + "and o.step in ('COMMITTED', 'MR_PENDING')")
    int claimMrRecovery(@Param("id") Long id,
                        @Param("expectedAttempt") int expectedAttempt,
                        @Param("now") Instant now);

    /**
     * 手动核对的认领：<b>只校验状态与 {@code attempt}，不校验两个时间闸门</b>。
     *
     * <p>为什么不复用 {@link #claimForRecovery}：那里的两个时间条件是<b>排期</b>用的——
     * 「还没到点，先别去打扰上游」「退避没到期，别急着重查」。用户点「核对提交」时，
     * 他说的正是「就现在查」；让他等一个后台的退避窗口是荒谬的。刚 {@code markSending}
     * 出来的行也一样：他要查的那一次，恰恰可能是几十毫秒前刚发出去的那一次。</p>
     *
     * <p><b>这不构成「状态分叉」</b>：状态集合仍是同一个 {@code OutboxState.RECOVERABLE}，
     * 分叉的只是排期，而排期本来就分两种主体——系统按退避排，人按自己的节奏。
     * 状态闸门一个都不能松：终态、已认领成功的行仍然碰不得。</p>
     *
     * @return 1 表示认领成功，0 表示已被别人先认领 / 状态不允许
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update CodegenPublishOutbox o set o.attempt = o.attempt + 1, o.updatedAt = :now "
            + "where o.id = :id and o.attempt = :expectedAttempt and o.state in :states")
    int claimForManualCheck(@Param("id") Long id,
                            @Param("expectedAttempt") int expectedAttempt,
                            @Param("states") Collection<OutboxState> states,
                            @Param("now") Instant now);
}
