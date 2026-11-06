package com.bank.aird.repository;

import com.bank.aird.entity.RepoChangeDependency;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 跨仓库变更依赖仓储。
 */
public interface RepoChangeDependencyRepository extends JpaRepository<RepoChangeDependency, Long> {

    List<RepoChangeDependency> findByRequirementId(Long requirementId);

    boolean existsByFromRepoIdOrToRepoId(Long fromRepoId, Long toRepoId);
}
