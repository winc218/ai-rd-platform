package com.bank.aird.repository;

import com.bank.aird.entity.RepoMemoryChunk;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 代码片段索引仓储。
 */
public interface RepoMemoryChunkRepository extends JpaRepository<RepoMemoryChunk, Long> {

    List<RepoMemoryChunk> findByRepoId(Long repoId);

    List<RepoMemoryChunk> findByIndexId(Long indexId);

    void deleteByRepoId(Long repoId);
}
