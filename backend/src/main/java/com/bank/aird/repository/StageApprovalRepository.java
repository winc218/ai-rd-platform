package com.bank.aird.repository;

import com.bank.aird.entity.StageApproval;
import com.bank.aird.enums.EscalationLevel;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.insights.ApprRow;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 卡点留痕仓储（确认/打回/回滚混排时间线）。
 */
public interface StageApprovalRepository extends JpaRepository<StageApproval, Long> {

    List<StageApproval> findByRequirementIdOrderByOperateTimeAsc(Long requirementId);

    /**
     * 该需求该阶段最近一次「某动作」的记录。
     *
     * <p><b>为什么要 {@code IdDesc} 兜底</b>：{@code operateTime} 来自 {@code Instant.now()}，
     * 而 Windows 上系统时钟粒度约 1ms——同一毫秒内连写多条（一次测试里连打回 4 次就是这样）会出现
     * <b>完全相同的 operateTime</b>。只按 operateTime 排序时，「最近一条」由数据库的物理顺序决定，
     * 于是同一份代码时红时绿（实测：全量 8 次里红 3 次，摘出来单跑恒绿）。
     * id 是雪花 ID，单调递增，用它做兜底即可把「最近」钉死。</p>
     */
    Optional<StageApproval> findTopByRequirementIdAndStageAndActionOrderByOperateTimeDescIdDesc(
            Long requirementId, String stage, StageAction action);

    /** 按阶段升序取全部记录（用于「自上次通过以来的连续打回次数」实时计算）。 */
    List<StageApproval> findByRequirementIdAndStageOrderByOperateTimeAsc(Long requirementId, String stage);

    /** 该需求最近一条留痕（打回记录查询缺省口径 / 待办文案取 lastRejectTarget）。 */
    Optional<StageApproval> findTopByRequirementIdOrderByOperateTimeDesc(Long requirementId);

    /** 该需求最近一条指定动作的留痕。 */
    Optional<StageApproval> findTopByRequirementIdAndActionOrderByOperateTimeDesc(
            Long requirementId, StageAction action);

    /** 打回时间线倒序（前端「操作记录」区）。 */
    List<StageApproval> findByRequirementIdOrderByOperateTimeDesc(Long requirementId);

    /** 该需求全部打回记录（含确认混排时的过滤口径）。 */
    List<StageApproval> findByRequirementIdAndActionOrderByOperateTimeDesc(
            Long requirementId, StageAction action);

    /** 批量打回记录（处方 4：待办一次查回后按需求取最近一条，替代逐需求 N+1）。 */
    /**
     * 一批需求里「某动作」的记录（{@code operateTime} 倒序，<b>id 倒序兜底</b>）。
     *
     * <p>调用方（待办聚合）用「每个需求的第一条 = 最近一条」。没有 id 兜底时，同一毫秒内的多条
     * 打回顺序不定，会挑到 seq=3（WARN）而不是 seq=4（FORCED_MANUAL），于是「达上限需人工介入」
     * 的待办时而出现时而不出现。详见 {@code TodoReworkOwnershipTest} 里那条偶发用例的复盘。</p>
     */
    List<StageApproval> findByRequirementIdInAndActionOrderByOperateTimeDescIdDesc(
            java.util.Collection<Long> requirementIds, StageAction action);

    long countByRequirementIdAndStageAndAction(Long requirementId, String stage, StageAction action);

    // ==================== 用量看板（v1.4，只读投影，勿与上面的实体查询混用） ====================

    /**
     * 用量看板 Q-APPR-WIN：窗口内的留痕标量投影（M2 完成数、M6 一次通过率的分母、M7 打回升级）。
     *
     * <p><b>为什么投影而不是 select 实体</b>：与 Q-AI 同因——看板扫的是整段时间窗，
     * 本表虽然有 {@code comment_text TEXT}，但真正的原因是<b>口径需要 id</b>：
     * 同毫秒多次操作时必须用雪花 id 兜底排序（见类内
     * {@code findTopByRequirementIdAndStageAndActionOrderByOperateTimeDescIdDesc} 的实测事故记录），
     * 而派生查询拿不到"每个需求每阶段最早一条"这种形状。</p>
     *
     * <p><b>索引</b>：{@code idx_sa_stage_time(stage, operate_time)}（V44）在带 stage 条件时才最合用；
     * 本查询只有时间条件，规划器会走它的 {@code (stage, operate_time)} 前缀扫描或全表过滤。
     * 表量级 = 需求数 × 阶段数 × 回滚次数，见设计 §9.2 R4 的升级条件。</p>
     *
     * @param fromInclusive 窗口下界（含）
     * @param toExclusive   窗口上界（不含）
     * @return 窗口内的留痕投影行
     */
    @Query("select new com.bank.aird.repository.insights.ApprRow("
            + "a.requirementId, a.stage, a.action, a.operateTime, a.id, a.escalationLevel, a.respondedAt) "
            + "from StageApproval a "
            + "where a.operateTime >= :fromInclusive and a.operateTime < :toExclusive")
    List<ApprRow> findWindowRows(@Param("fromInclusive") Instant fromInclusive,
                                 @Param("toExclusive") Instant toExclusive);

    /**
     * 用量看板 Q-APPR-REJ：某需求在<b>历史上任意时刻</b>是否有过打回（M6 一次通过率的分子判据）。
     *
     * <p><b>为什么下界必须放开</b>：「一次通过」的定义是"这个确认之前<b>从未</b>被打回过"。
     * 如果把 REJECT 也限制在窗口内，那么"上个月被打回、这个月通过"会被算成一次通过，
     * 指标会系统性偏高——而这恰好与页面要回答的问题（质量在变好还是变差）相反。</p>
     *
     * <p><b>为什么投影 {@code escalationLevel} / {@code respondedAt}（虽然本查询不用）</b>：
     * 构造器表达式里的 {@code null} 字面量需要 Hibernate 自己推断类型，而这里有两个可空枚举/时间列，
     * 推断失败就是运行时 {@code QueryException}。两列本来就属于该实体，多投影两个标量成本为 0，
     * 换来的是"这条查询不会因为 Hibernate 版本变化而炸"。</p>
     *
     * <p><b>全表过滤的代价</b>：{@code action} 不在任何索引里（{@code idx_sa_* } 都以 requirement_id
     * 或 stage 打头）。见设计 §9.2 R4：若生产 {@code stage_approval} &gt; 50 万行，
     * 需要在 V44 补 {@code (action, stage, operate_time)}。</p>
     *
     * @param action     动作（{@link StageAction#REJECT}）
     * @param stages     4 个卡点阶段名（①③④⑧）
     * @param toExclusive 窗口上界（不含）：只需要"确认之前"的打回，确认之后的与本期无关
     * @return 历史上（下界不限）落在给定阶段集合内的打回投影行
     */
    @Query("select new com.bank.aird.repository.insights.ApprRow("
            + "a.requirementId, a.stage, a.action, a.operateTime, a.id, a.escalationLevel, a.respondedAt) "
            + "from StageApproval a "
            + "where a.action = :action and a.stage in :stages and a.operateTime < :toExclusive")
    List<ApprRow> findRejectRows(@Param("action") StageAction action,
                                 @Param("stages") Collection<String> stages,
                                 @Param("toExclusive") Instant toExclusive);

    /**
     * 用量看板 P5：连续打回达上限且<b>未响应</b>、且已超过阈值的留痕（巡检项，无窗口）。
     *
     * <p><b>为什么不能用 Q-APPR-WIN</b>：P5 判的是"到现在还没响应"，它必须能看到
     * <b>窗口之前</b>发生的事——一个挂了 40 天的强制人工升级，恰好不在"近 30 天"里，
     * 而它正是巡检最该报的那一条。</p>
     *
     * <p><b>索引</b>：{@code idx_sa_escalation_time(escalation_level, operate_time)}（V44）。
     * FORCED_MANUAL 行极稀少 → 选择性高，是 V44 四条索引里收益最大的一条。</p>
     *
     * @param level     升级级别（{@link EscalationLevel#FORCED_MANUAL}）
     * @param threshold 阈值时刻：{@code operateTime < threshold} 才算超时
     * @return 达上限未响应且已超时的留痕
     */
    @Query("select new com.bank.aird.repository.insights.ApprRow("
            + "a.requirementId, a.stage, a.action, a.operateTime, a.id, a.escalationLevel, a.respondedAt) "
            + "from StageApproval a "
            + "where a.escalationLevel = :level and a.respondedAt is null "
            + "and a.operateTime < :threshold")
    List<ApprRow> findForcedManualBefore(@Param("level") EscalationLevel level,
                                         @Param("threshold") Instant threshold);
}
