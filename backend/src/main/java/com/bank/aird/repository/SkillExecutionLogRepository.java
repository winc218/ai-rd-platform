package com.bank.aird.repository;

import com.bank.aird.entity.SkillExecutionLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SkillExecutionLogRepository extends JpaRepository<SkillExecutionLog, Long> {
    List<SkillExecutionLog> findByRequirementIdOrderByIdAsc(Long requirementId);
    boolean existsBySkillVersionId(Long skillVersionId);

    /** v1.2：执行留痕分页（{@code GET /ai/executions}）。 */
    Page<SkillExecutionLog> findByRequirementId(Long requirementId, Pageable pageable);

    /**
     * 分页 + 阶段过滤（{@code GET /ai/executions?stage=}）。
     *
     * <p><b>为什么过滤必须下沉到 SQL</b>：旧实现在 {@code AiRunQueryService} 里先整页查出来、
     * 再用 {@code stream().filter()} 过滤，但 {@code total} 用的是<b>未过滤</b>的
     * {@code getTotalElements()}。后果是加了 {@code stage} 之后 {@code total} 仍是全部执行记录数，
     * 前端分页器按它算出多页，翻到第 2 页是<b>空的</b>——页面看起来像"数据丢了"。
     * 过滤下沉后 total 与 records 同口径，空页消失。</p>
     *
     * <p>这里用派生查询而不是带 {@code :stage is null} 的 {@code @Query}：后者在参数为 null 时
     * 依赖 Hibernate 的参数类型推断，一旦推断失败就是运行时 500。派生查询每个条件各一个方法，
     * 由调用方显式选路，行为确定。</p>
     */
    Page<SkillExecutionLog> findByRequirementIdAndStage(Long requirementId, String stage,
                                                        Pageable pageable);

    /** 分页 + 模式过滤（{@code GET /ai/executions?aiMode=}）。 */
    Page<SkillExecutionLog> findByRequirementIdAndAiMode(Long requirementId, String aiMode,
                                                         Pageable pageable);

    /** 分页 + 阶段 + 模式过滤（两个筛选同时给）。 */
    Page<SkillExecutionLog> findByRequirementIdAndStageAndAiMode(Long requirementId, String stage,
                                                                 String aiMode, Pageable pageable);
}
