package com.bank.aird.repository;

import com.bank.aird.entity.RepoModule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 仓库模块清单仓储。
 */
public interface RepoModuleRepository extends JpaRepository<RepoModule, Long> {

    List<RepoModule> findByRepoIdOrderBySortAsc(Long repoId);

    Optional<RepoModule> findByRepoIdAndModulePath(Long repoId, String modulePath);

    boolean existsByRepoIdAndModulePath(Long repoId, String modulePath);

    long countByRepoId(Long repoId);

    void deleteByRepoId(Long repoId);
}
