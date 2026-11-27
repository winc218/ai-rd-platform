package com.bank.aird.repository;

import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.enums.AcStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface AcceptanceCriteriaRepository extends JpaRepository<AcceptanceCriteria, Long> {
    List<AcceptanceCriteria> findByUserStoryIdOrderByCodeAsc(Long userStoryId);
    long countByUserStoryId(Long userStoryId);
    long countByUserStoryIdAndStatus(Long userStoryId, AcStatus status);
    void deleteByUserStoryId(Long userStoryId);

    /**
     * 一批故事的 AC（批量防 N+1；排序固定为"故事升序 + AC 编号升序"，让同一个故事的 AC 连续）。
     *
     * <p>⑧ 门禁汇总按需求一次取回全部故事的 AC，逐故事查会变成 O(故事数) 条 SQL，
     * 而需求详情页在门禁开启后每次渲染都要走这条路。</p>
     */
    @Query("select a from AcceptanceCriteria a where a.userStoryId in :storyIds "
            + "order by a.userStoryId asc, a.code asc")
    List<AcceptanceCriteria> findByUserStoryIdIn(@Param("storyIds") Collection<Long> storyIds);
}
