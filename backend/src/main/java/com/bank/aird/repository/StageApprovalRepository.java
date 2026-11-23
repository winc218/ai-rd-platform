package com.bank.aird.repository;

import com.bank.aird.entity.StageApproval;
import com.bank.aird.enums.StageAction;
import org.springframework.data.jpa.repository.JpaRepository;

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
}
