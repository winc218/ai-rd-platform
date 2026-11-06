package com.bank.aird.repository;

import com.bank.aird.entity.StoryRepoLink;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 用户故事 ↔ 仓库关联仓储（故事级精调）。
 */
public interface StoryRepoLinkRepository extends JpaRepository<StoryRepoLink, Long> {

    List<StoryRepoLink> findByUserStoryId(Long userStoryId);

    Optional<StoryRepoLink> findByIdAndUserStoryId(Long id, Long userStoryId);

    long countByUserStoryId(Long userStoryId);

    boolean existsByRepoId(Long repoId);

    void deleteByUserStoryId(Long userStoryId);
}
