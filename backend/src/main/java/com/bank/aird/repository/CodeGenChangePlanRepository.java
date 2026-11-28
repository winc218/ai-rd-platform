package com.bank.aird.repository;

import com.bank.aird.entity.CodeGenChangePlan;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

/**
 * 改动计划仓储（P0-1，V47）。
 *
 * <p>确认动作的并发正确性靠下面那条<b>条件 UPDATE</b>，不靠"先查再改"——
 * 后者在两个人同时点确认时会各自读到 {@code PENDING}，然后各生成一次、各付一份 token。</p>
 */
public interface CodeGenChangePlanRepository extends JpaRepository<CodeGenChangePlan, Long> {

    /** 一条任务只有一份当前计划（唯一约束 {@code uk_code_gen_plan_task}）。 */
    Optional<CodeGenChangePlan> findByTaskId(Long taskId);

    /**
     * 抢占式确认：<b>只有当前状态仍是 {@code from} 时才会更新成功</b>。
     *
     * <p>返回 0 行 = 别人抢先确认了、或这份计划已被放弃。调用方据此直接返回当前状态，
     * <b>不得</b>再发起生成。</p>
     *
     * <p>为什么把 {@code keepPathsJson} 一起写：快照必须与状态跃迁<b>在同一条语句里</b>落定。
     * 分成两条，中间那一刻的状态是"已确认但没有清单"，而生成恰恰读清单。</p>
     */
    @Modifying
    @Query("update CodeGenChangePlan p set p.status = :to, p.keepPathsJson = :keepPaths, "
            + "p.confirmedBy = :operator, p.confirmedAt = :at, p.updatedAt = :at "
            + "where p.id = :id and p.status = :from")
    int markConfirmed(@Param("id") Long id,
                      @Param("from") String from,
                      @Param("to") String to,
                      @Param("keepPaths") String keepPathsJson,
                      @Param("operator") String operator,
                      @Param("at") Instant at);

    /** 放弃：同样只允许从 {@code PENDING} 跃迁，返回 0 行表示已经被人处理过。 */
    @Modifying
    @Query("update CodeGenChangePlan p set p.status = :to, p.updatedAt = :at "
            + "where p.id = :id and p.status = :from")
    int markAbandoned(@Param("id") Long id,
                      @Param("from") String from,
                      @Param("to") String to,
                      @Param("at") Instant at);
}
