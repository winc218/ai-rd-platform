package com.bank.aird.repository;

import com.bank.aird.entity.RepoProfileDraft;
import com.bank.aird.enums.DraftStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 仓库档案草稿仓储。
 */
public interface RepoProfileDraftRepository extends JpaRepository<RepoProfileDraft, Long> {

    /** 当前待确认草稿。 */
    Optional<RepoProfileDraft> findFirstByRepoIdAndStatusOrderByCreatedAtDesc(Long repoId, DraftStatus status);

    List<RepoProfileDraft> findByRepoIdOrderByCreatedAtDesc(Long repoId);

    void deleteByRepoId(Long repoId);
}
