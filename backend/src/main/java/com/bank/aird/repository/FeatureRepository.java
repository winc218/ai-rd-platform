package com.bank.aird.repository;

import com.bank.aird.entity.Feature;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * 特性仓储。
 *
 * <p><b>版本化纪律（系统设计 §2.4）</b>：{@link #findByRequirementId} 用 {@code @Query}
 * <b>覆盖同名派发方法</b>，把「只看当前版（active=true）」这一安全默认值钉在仓储层，
 * 使既有调用点零改动即自动变正确；需要历史版本必须显式调用
 * {@link #findAllVersionsByRequirementId} / {@link #findByRequirementIdAndVersion}。</p>
 */
public interface FeatureRepository extends JpaRepository<Feature, Long> {

    /** 当前版特性（active=true）。调用点零改动，语义收紧为「当前版」。 */
    @Query("select f from Feature f where f.requirementId = :rid and f.active = true order by f.code asc")
    List<Feature> findByRequirementId(@Param("rid") Long rid);

    /** 当前版特性（批量，处方 2：一次 IN 查询替代逐需求 N+1）。 */
    @Query("select f from Feature f where f.requirementId in :rids and f.active = true order by f.code asc")
    List<Feature> findByRequirementIdIn(@Param("rids") java.util.Collection<Long> rids);

    /** 全版本特性（版本切换 / 对比 / 版本清单使用）。 */
    @Query("select f from Feature f where f.requirementId = :rid order by f.version asc, f.code asc")
    List<Feature> findAllVersionsByRequirementId(@Param("rid") Long rid);

    /** 指定版本的特性（含 active=false 行）。 */
    @Query("select f from Feature f where f.requirementId = :rid and f.version = :version order by f.code asc")
    List<Feature> findByRequirementIdAndVersion(@Param("rid") Long rid, @Param("version") Integer version);

    /** 当前版特性数量（替代 countByRequirementId，编译期暴露所有调用点）。 */
    long countByRequirementIdAndActiveTrue(Long requirementId);

    Optional<Feature> findByCode(String code);
}
