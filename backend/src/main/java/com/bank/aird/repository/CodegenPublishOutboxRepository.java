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

    /** 恢复任务扫描：指定状态且超过阈值未更新的行。 */
    List<CodegenPublishOutbox> findByStateInAndUpdatedAtBefore(Collection<OutboxState> states, Instant before);

    /**
     * 认领（乐观锁）：只有 {@code attempt} 仍等于读到的值时才成功。
     *
     * <p>用「条件更新 + 影响行数」而不是先查再改：两个恢复线程同时读到同一行时，
     * 只有一条 UPDATE 能命中 {@code attempt = :expectedAttempt}，另一条影响 0 行。</p>
     *
     * @return 1 表示认领成功，0 表示已被别人先认领
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update CodegenPublishOutbox o set o.attempt = o.attempt + 1, o.updatedAt = :now "
            + "where o.id = :id and o.attempt = :expectedAttempt "
            + "and o.state in ('SENDING', 'UNKNOWN', 'FAILED_RETRYABLE')")
    int claimForRecovery(@Param("id") Long id,
                         @Param("expectedAttempt") int expectedAttempt,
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
}
