package com.bank.aird.repository;

import com.bank.aird.entity.GenerationTask;
import com.bank.aird.enums.GenerationState;
import com.bank.aird.enums.MergedStageEnum;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 生成任务仓储（前端轮询 / 产物追溯的唯一真源）。
 */
public interface GenerationTaskRepository extends JpaRepository<GenerationTask, Long> {

    /** 该需求该阶段最近一条任务（generation-status 缺省按 stage 取）。 */
    Optional<GenerationTask> findTopByRequirementIdAndStageOrderByCreatedAtDesc(
            Long requirementId, MergedStageEnum stage);

    /** 该需求最近一条任务（generation-status 省略 stage 时）。 */
    Optional<GenerationTask> findTopByRequirementIdOrderByCreatedAtDesc(Long requirementId);

    /** 该需求某阶段的全部任务（倒序）。 */
    List<GenerationTask> findByRequirementIdAndStageOrderByCreatedAtDesc(
            Long requirementId, MergedStageEnum stage);

    /** 进行中（PENDING/RUNNING）任务——待办聚合与并发保护。 */
    List<GenerationTask> findByRequirementIdAndStateIn(Long requirementId, Collection<GenerationState> states);

    /** 批量进行中任务（处方 4：待办一次查回后按需求分组，替代逐需求 N+1）。 */
    List<GenerationTask> findByRequirementIdInAndStateIn(Collection<Long> requirementIds,
                                                         Collection<GenerationState> states);

    /** 进行中任务（按阶段集合过滤，用于 STAGE_REWORK 待办）。 */
    List<GenerationTask> findByRequirementIdAndStageInAndStateIn(
            Long requirementId, Collection<MergedStageEnum> stages, Collection<GenerationState> states);

    /** 悬挂任务回收（进程重启后 RUNNING 超过阈值）。 */
    List<GenerationTask> findByStateAndStartedAtBefore(GenerationState state, Instant before);

    /** 该需求指定版本的生成任务（版本清单回填 revisionNote）。 */
    Optional<GenerationTask> findFirstByRequirementIdAndVersionToOrderByCreatedAtDesc(
            Long requirementId, Integer versionTo);

    /** 关联打回记录的生成任务。 */
    Optional<GenerationTask> findFirstByRejectRecordId(Long rejectRecordId);
}
