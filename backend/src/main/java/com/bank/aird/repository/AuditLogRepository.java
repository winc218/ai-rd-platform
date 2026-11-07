package com.bank.aird.repository;

import com.bank.aird.entity.AuditLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 审计日志仓储（只读分页 + 导出封顶）。
 *
 * <p><b>性能口径（处方 1）</b>：列表一律走数据库分页（1 条 count + 1 条分页查询），
 * 不再提供「全量装载」入口；排序固定 {@code created_at DESC, id DESC}，时间相同的行按雪花 id 倒序，
 * 翻页不重复/不跳行。索引见 Flyway {@code V21__audit_log_pagination.sql}。</p>
 */
public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {

    /** 全局分页（走 {@code idx_al_created_at}）。 */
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
}
