package com.bank.aird.repository;

import com.bank.aird.entity.CodeGenChangePlanItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

/**
 * 改动计划明细仓储（P0-1，V47）。
 */
public interface CodeGenChangePlanItemRepository extends JpaRepository<CodeGenChangePlanItem, Long> {

    /** 一份计划的全部明细（按路径排序——界面逐行渲染与快照生成都要求顺序稳定）。 */
    List<CodeGenChangePlanItem> findByPlanIdOrderByFilePathAsc(Long planId);

    long countByPlanId(Long planId);

    /**
     * 一次性把"保留哪些"落到 {@code kept} 上（未列出的置 false）。
     *
     * <p>用一条语句而不是循环逐行更新：循环在两个请求交错时会得到"前半截是甲的、后半截是乙的"
     * 勾选态，而人看到的结果既不是甲点的也不是乙点的。</p>
     *
     * <p><b>调用前必须保证 {@code keepPaths} 非空</b>：空集合会让 {@code in ()} 变成非法 SQL
     * （确认接口已经在服务层把空清单挡成 400）。</p>
     */
    @Modifying
    @Query("update CodeGenChangePlanItem i "
            + "set i.kept = (case when i.filePath in :keepPaths then true else false end) "
            + "where i.planId = :planId")
    int applyKeep(@Param("planId") Long planId, @Param("keepPaths") Collection<String> keepPaths);
}
