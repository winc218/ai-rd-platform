package com.bank.aird.repository;

import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.repository.insights.AiRow;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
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

    /**
     * 用量看板 Q-AI：窗口内的<b>标量投影</b>，三区 M11~M16 的唯一取数入口。
     *
     * <p><b>为什么必须投影而不是 select 实体</b>：本表有 {@code rendered_prompt} /
     * {@code structured_output_json} / {@code exec_result_json} 三个 LONGTEXT
     * （{@code V1:352-357}）。看板要扫整个时间窗，select 实体等于把几十 MB 字符串
     * 全拖进堆 —— 这正是 {@code AuditLogService.java:37-39} 记的 L 档 OOM 根因
     * （30 万行 81.5 MB）。这里只取 9 个标量列。</p>
     *
     * <p><b>为什么没有 stage / aiMode 条件</b>：PRD §4.4 的 5 个筛选全部在内存里应用
     * （{@code InsightsRowLoader}）。若下推到 SQL 会得到 2⁴ 个 {@code @Query} 组合；
     * 而 {@code :param is null or ...} 的写法在本仓已被明确记为运行时 500 风险
     * （见本类上方 {@code findByRequirementIdAndStage} 的注释）。筛选不减少扫描量，
     * 只减少展示量 —— 成本上界由"窗口 ≤ 90 天 + 只投影标量"保证。</p>
     *
     * <p><b>索引</b>：走 V44 的 {@code idx_sel_started(started_at)}。
     * 既有的 {@code idx_sel_stage_started(stage, started_at)} 以 stage 打头，
     * 本查询不带 stage 条件，用不上它。</p>
     *
     * <p><b>列顺序</b>：必须与 {@link AiRow} 的规范构造器逐字一致（9 列）。
     * 改这里就要改 record，改 record 就要改 {@code InsightsRowLoaderTest} 里那条列语义断言。</p>
     *
     * @param fromInclusive 窗口下界（含）
     * @param toExclusive   窗口上界（不含）
     * @return 窗口内的调用投影行（不排序：分桶全部在内存做，SQL 侧排序是白花代价）
     */
    @Query("select new com.bank.aird.repository.insights.AiRow("
            + "l.requirementId, l.stage, l.startedAt, l.aiMode, l.execStatus, l.modelName, "
            + "l.latencyMs, l.promptTokens, l.completionTokens) "
            + "from SkillExecutionLog l "
            + "where l.startedAt >= :fromInclusive and l.startedAt < :toExclusive")
    List<AiRow> findWindowRows(@Param("fromInclusive") Instant fromInclusive,
                               @Param("toExclusive") Instant toExclusive);

    /**
     * 全表最早的 {@code started_at}（self-check 的 {@code dataWindow}）。
     *
     * <p>用途是"时区体检"：把最早一条记录的时间摆到页面上，客户能发现
     * "这跟我第一次用的时间差了整 8 小时"——这是存储时区偏移唯一的人工可发现路径
     * （自动发现要改 {@code jdbc.time_zone}，属本轮禁区 D-3）。</p>
     *
     * @return 最早时刻；表为空时 null
     */
    @Query("select min(l.startedAt) from SkillExecutionLog l where l.startedAt is not null")
    Instant findEarliestStartedAt();

    /**
     * 全表最晚的 {@code started_at}（self-check：判断"最近 7 天是否完全没新记录"）。
     *
     * @return 最晚时刻；表为空时 null
     */
    @Query("select max(l.startedAt) from SkillExecutionLog l where l.startedAt is not null")
    Instant findLatestStartedAt();
}
