package com.bank.aird.repository;

import com.bank.aird.entity.RepoMemoryChangeLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 仓库记忆增量变更记录仓储。
 */
public interface RepoMemoryChangeLogRepository extends JpaRepository<RepoMemoryChangeLog, Long> {

    List<RepoMemoryChangeLog> findByRepoIdOrderByCreatedAtDesc(Long repoId);
}
