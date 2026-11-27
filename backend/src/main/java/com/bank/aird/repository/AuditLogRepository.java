package com.bank.aird.repository;

import com.bank.aird.entity.AuditLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 审计日志仓储（只读分页 + 检索 + 导出封顶）。
 *
 * <p><b>性能口径（处方 1）</b>：列表一律走数据库分页（1 条 count + 1 条分页查询），
 * 不再提供「全量装载」入口；排序固定 {@code created_at DESC, id DESC}，时间相同的行按雪花 id 倒序，
 * 翻页不重复/不跳行。索引见 Flyway {@code V21__audit_log_pagination.sql}。</p>
 *
 * <p><b>v1.1 审计检索（A3）</b>：可选条件（需求 ID / 关键字解析出的需求 ID 集合 / 动作 / 时间范围）
 * 由 {@link JpaSpecificationExecutor} 动态组合，条件为空时不加谓词，保持旧调用口径。</p>
 */
public interface AuditLogRepository extends JpaRepository<AuditLog, Long>, JpaSpecificationExecutor<AuditLog> {

    /**
     * 全局分页（走 {@code idx_al_created_at}）。
     *
     * <p><b>用量看板的 self-check 复用它取"最新一条审计"</b>：
     * {@code findAllByOrderByCreatedAtDescIdDesc(PageRequest.of(0, 1))} 就是设计里那个
     * {@code latestAudit}。**没有新增 {@code findLatestRow()}** —— 那会是同一件事的第二份实现，
     * 而方法名本身已经把"created_at DESC, id DESC"这套双键纪律写在签名里了
     * （双键排序的必要性见设计 §0.3：只按 created_at 排序时，同一毫秒内的
     * {@code DATA_PURGE} 与第一个业务动作谁在前由物理顺序决定，横幅会随机闪）。</p>
     */
    Page<AuditLog> findAllByOrderByCreatedAtDescIdDesc(Pageable pageable);

    /** 按需求分页（走 {@code idx_al_req_created}）。requirementId 不存在时自然返回空页。 */
    Page<AuditLog> findByRequirementIdOrderByCreatedAtDescIdDesc(Long requirementId, Pageable pageable);

    /**
     * 该需求是否留有指定动作的审计（门禁取「已执行确认交付设定」标记用）。
     *
     * <p>用 {@code exists} 而非拉全量审计行：④ 门禁现在也会在阻断放行时执行，
     * 不能每次都把该需求的审计全表扫描到内存里。</p>
     */
    boolean existsByRequirementIdAndAction(Long requirementId, String action);

    /** 按需求计数（导出封顶/按需求统计用，走 {@code idx_al_req_created} 前缀）。 */
    long countByRequirementId(Long requirementId);

    /** 该需求最近一条指定动作的审计（B1：④ 门禁「已自动确认」的时间/操作人取真实留痕）。 */
    java.util.Optional<AuditLog> findTopByRequirementIdAndActionOrderByCreatedAtDescIdDesc(
            Long requirementId, String action);

    /**
     * 用量看板 Q-AUDIT：窗口内的「阶段流转」标量投影（M5 阶段停留 + M10 卡点进入时刻）。
     *
     * <p><b>为什么必须带 {@code stageTo is not null}</b>：{@code audit_log} 里既记流转
     * （{@code stage_to} 有值）也记纯业务动作（{@code stage_to} 为空，如认领、导出、清除）。
     * 把后者算进"阶段停留"会让停留时长出现 0 秒的假段落，Top3 直接被噪声占满。</p>
     *
     * <p><b>为什么下界是 {@code lookbackFrom} 而不是窗口起点</b>：停留时长 = 相邻两条审计之差。
     * 窗口内第一条流转的"上一跳"通常落在窗口<b>之前</b>；只取窗口内的话，
     * 每条需求的第一段停留全部丢失，样本系统性偏少（设计 §3.2 M5 的偏差②）。
     * 调用方按 {@code app.insights.dwell-lookback-days}（默认 90）把下界往前推。</p>
     *
     * <p><b>索引</b>：{@code idx_al_created_at}（V21:17）。V44 明确<b>不给 audit_log 加索引</b>
     * ——三条既有索引已经覆盖本设计全部 audit 查询（理由写在 V44 ④ 段）。</p>
     *
     * @param lookbackFrom 回溯下界（含）
     * @param toExclusive  窗口上界（不含）
     * @return 阶段流转投影行（不排序：分组与排序在内存按 requirementId 做）
     */
    @Query("select new com.bank.aird.repository.insights.AuditHopRow("
            + "a.requirementId, a.stageTo, a.createdAt) "
            + "from AuditLog a "
            + "where a.stageTo is not null and a.createdAt >= :lookbackFrom and a.createdAt < :toExclusive")
    java.util.List<com.bank.aird.repository.insights.AuditHopRow> findHops(
            @Param("lookbackFrom") java.time.Instant lookbackFrom,
            @Param("toExclusive") java.time.Instant toExclusive);

    /**
     * 某动作的审计条数（用量看板 self-check：{@code dataPurgeAudit}）。
     *
     * <p>派生查询即可，走 {@code idx_al_action_created(action, created_at)} 的 action 前缀
     * （V22:14）。不写 {@code nativeQuery}：同一个脚本要同时跑 H2 与 MySQL（设计 §9.2 R1）。</p>
     *
     * @param action 动作名（如 {@code DATA_PURGE}）
     * @return 条数
     */
    long countByAction(String action);

    /**
     * <b>除某动作以外</b>的审计条数（用量看板 self-check：{@code businessAuditLog}）。
     *
     * <p>为什么需要它：清除动作自己会补写一条 {@code DATA_PURGE} 审计，
     * 所以"清楚后是否还剩业务留痕"必须把这一条排除掉才能判断（设计 §0.3 分支 A 的分子）。
     * 用派生查询而不是 {@code action <> ?} 的 {@code @Query}：行为确定，
     * 且 {@code NoDeadParameterTest} 不会因为它产生一个"看起来没用"的参数。</p>
     *
     * @param action 要排除的动作名（{@code DATA_PURGE}）
     * @return 条数
     */
    long countByActionNot(String action);

    /**
     * 最近一条<b>业务</b>审计（排除某个动作）—— self-check 的 {@code newestBusinessAuditAt}。
     *
     * <p>为什么要排除：清除动作会写一条 {@code DATA_PURGE}，它不是业务动作。
     * 不排除的话，"最后一次真实业务动作是什么时候"会被清除动作本身覆盖，
     * 于是"清除后还有没有人在用"这个问题永远答不出来。</p>
     *
     * <p>排序沿用本类定死的双键纪律 {@code created_at DESC, id DESC}（同毫秒也必须稳定）。</p>
     *
     * @param action 要排除的动作名（{@code DATA_PURGE}）
     * @return 最近一条业务审计；没有则为空
     */
    java.util.Optional<AuditLog> findTopByActionNotOrderByCreatedAtDescIdDesc(String action);

    /**
     * 全表最早 {@code created_at}（self-check 的 {@code dataWindow}，时区体检用）。
     *
     * @return 最早时刻；表为空时 null
     */
    @Query("select min(a.createdAt) from AuditLog a where a.createdAt is not null")
    java.time.Instant findEarliestCreatedAt();

    /**
     * 全表最晚 {@code created_at}（self-check 的 {@code dataWindow}）。
     *
     * @return 最晚时刻；表为空时 null
     */
    @Query("select max(a.createdAt) from AuditLog a where a.createdAt is not null")
    java.time.Instant findLatestCreatedAt();
}
