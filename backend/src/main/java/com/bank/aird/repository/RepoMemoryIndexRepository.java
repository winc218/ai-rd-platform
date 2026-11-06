package com.bank.aird.repository;

import com.bank.aird.entity.RepoMemoryIndex;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 仓库记忆索引元数据仓储。
 */
public interface RepoMemoryIndexRepository extends JpaRepository<RepoMemoryIndex, Long> {

    Optional<RepoMemoryIndex> findFirstByRepoIdOrderByCreatedAtDesc(Long repoId);

    List<RepoMemoryIndex> findByRepoId(Long repoId);

    void deleteByRepoId(Long repoId);
}
