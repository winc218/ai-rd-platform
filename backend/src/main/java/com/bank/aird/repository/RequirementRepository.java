package com.bank.aird.repository;

import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.RequirementStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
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

    /**
     * 用量看板 Q-REQ：<b>在办 + 窗口内新建</b>的标量投影（一区 M1~M4、二区 M9/M10 的公共输入）。
     *
     * <p><b>为什么谓词是"未归档 或 窗口内新建"</b>：只取 {@code archived=false} 会漏掉
     * "窗口内刚建又刚归档"的需求（M1 新建数就少算了）；只按时间取又要把历史归档全拖进来。
     * 两者的并集既是看板需要的最小集合，又保证 M1 的计数正确。</p>
     *
     * <p><b>为什么不投影 {@code contentText}</b>：那是 LONGTEXT（需求正文）。
     * 本表体量假设"每客户 &lt; 1 万行"（设计 §9.2 R6），7 个标量列 ≈ 1 MB；
     * 一旦带上正文，同样的行数会变成几十 MB 甚至更多。</p>
     *
     * <p><b>索引</b>：{@code idx_requirement_status} / {@code idx_requirement_plan}（V1:108-109）。
     * 本查询没有等值谓词，规划器大概率全表扫——这是刻意的，不为它加
     * {@code requirement(created_at)} 索引（V44 ④ 段写了理由与升级条件）。</p>
     *
     * @param from 窗口下界（含），只用于"窗口内新建"这一支
     * @return 在办需求 + 窗口内新建需求（可能有重复？不会：同一个 OR 谓词只返回一行一条）
     */
    @Query("select new com.bank.aird.repository.insights.ReqRow("
            + "r.id, r.code, r.title, r.status, r.archived, r.planId, r.createdAt) "
            + "from Requirement r "
            + "where r.archived = false or r.createdAt >= :from")
    List<com.bank.aird.repository.insights.ReqRow> findInsightsRows(@Param("from") Instant from);
}
