package com.bank.aird.repository;

import com.bank.aird.entity.UserStory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * 用户故事仓储。
 *
 * <p><b>版本化纪律（系统设计 §2.4）</b>：{@code findByRequirementId / findByFeatureId /
 * findBySprintId / findBySprintIdIsNull} 全部用 {@code @Query} 覆盖为「仅 active=true」。
 * 其中 {@code findBySprintIdIsNull}（Backlog）与 {@code ArtifactResultService.groupByStory}
 * 是最易漏的两处，已显式处理，否则旧版故事会漂进 Backlog / ⑤⑥⑦ 面板。</p>
 */
public interface UserStoryRepository extends JpaRepository<UserStory, Long> {

    /** 当前版故事（按需求）。 */
    @Query("select s from UserStory s where s.requirementId = :rid and s.active = true order by s.code asc")
    List<UserStory> findByRequirementId(@Param("rid") Long rid);

    /** 当前版故事（按特性）。 */
    @Query("select s from UserStory s where s.featureId = :fid and s.active = true order by s.code asc")
    List<UserStory> findByFeatureId(@Param("fid") Long fid);

    /** 当前版故事（批量，处方 2/4：一次 IN 查询替代逐特性 N+1）。 */
    @Query("select s from UserStory s where s.featureId in :fids and s.active = true order by s.code asc")
    List<UserStory> findByFeatureIdInAndActiveTrue(@Param("fids") java.util.Collection<Long> fids);

    /** 当前版故事（按迭代）。 */
    @Query("select s from UserStory s where s.sprintId = :sid and s.active = true order by s.code asc")
    List<UserStory> findBySprintId(@Param("sid") Long sid);

    /** 当前版故事（未入迭代 = Backlog）。必须显式加 active=true，否则旧版故事会漂进 Backlog。 */
    @Query("select s from UserStory s where s.sprintId is null and s.active = true order by s.code asc")
    List<UserStory> findBySprintIdIsNull();

    /** 全版本故事（版本切换 / 对比 / 版本清单使用）。 */
    @Query("select s from UserStory s where s.requirementId = :rid order by s.version asc, s.code asc")
    List<UserStory> findAllVersionsByRequirementId(@Param("rid") Long rid);

    /** 指定版本的故事（含 active=false 行）。 */
    @Query("select s from UserStory s where s.requirementId = :rid and s.version = :version order by s.code asc")
    List<UserStory> findByRequirementIdAndVersion(@Param("rid") Long rid, @Param("version") Integer version);

    /** 指定特性 + 指定版本的故事（版本对比辅助）。 */
    @Query("select s from UserStory s where s.featureId = :fid and s.version = :version order by s.code asc")
    List<UserStory> findByFeatureIdAndVersion(@Param("fid") Long fid, @Param("version") Integer version);

    Optional<UserStory> findByCode(String code);

    long countByFeatureIdAndActiveTrue(Long featureId);

    long countBySprintIdAndActiveTrue(Long sprintId);
}
