package com.bank.aird.repository;

import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.RequirementStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface RequirementRepository extends JpaRepository<Requirement, Long> {
    Optional<Requirement> findByCode(String code);
    List<Requirement> findByPlanId(Long planId);
    List<Requirement> findByStatus(RequirementStatus status);
    List<Requirement> findByStatusIn(List<RequirementStatus> statuses);
    List<Requirement> findByArchived(Boolean archived);

    /** 未归档 + 指定状态（处方 2：selectableTree 只取已完成需求，少扫全表）。 */
    List<Requirement> findByArchivedAndStatus(Boolean archived, RequirementStatus status);

    long countByArchived(Boolean archived);
    long countByPlanId(Long planId);

    /**
     * 审计检索 / 全局搜索用：编号或标题模糊匹配（大小写不敏感）返回需求 ID。
     *
     * <p>先把关键字解析成 ID 集合，再让审计分页走 {@code requirement_id IN (...)}，
     * 避免在 audit_log 的 count/分页查询里 join 需求表（§8.1）。</p>
     */
    @Query("select r.id from Requirement r where lower(r.code) like lower(concat('%', :kw, '%')) "
            + "or lower(r.title) like lower(concat('%', :kw, '%'))")
    List<Long> findIdsByCodeOrTitle(@Param("kw") String keyword);

    /**
     * 全局搜索（v1.1 TopBar）：编号/标题模糊、大小写不敏感，按 {@code updatedAt} 倒序；
     * 轻量返回由服务层裁剪，{@code Pageable} 只用于 limit。
     */
    @Query("select r from Requirement r where lower(r.code) like lower(concat('%', :kw, '%')) "
            + "or lower(r.title) like lower(concat('%', :kw, '%')) order by r.updatedAt desc")
    List<Requirement> searchByKeyword(@Param("kw") String keyword,
                                      org.springframework.data.domain.Pageable pageable);
}
