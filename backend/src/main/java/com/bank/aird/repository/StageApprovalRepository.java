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

    Optional<StageApproval> findTopByRequirementIdAndStageAndActionOrderByOperateTimeDesc(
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
    List<StageApproval> findByRequirementIdInAndActionOrderByOperateTimeDesc(
            java.util.Collection<Long> requirementIds, StageAction action);

    long countByRequirementIdAndStageAndAction(Long requirementId, String stage, StageAction action);
}
