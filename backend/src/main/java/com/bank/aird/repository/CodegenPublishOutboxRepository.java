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
}
