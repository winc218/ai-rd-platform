package com.bank.aird.repository;

import com.bank.aird.entity.RepoProfile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 仓库档案仓储（权威基线）。
 */
public interface RepoProfileRepository extends JpaRepository<RepoProfile, Long> {

    List<RepoProfile> findByRepoIdOrderByVersionDesc(Long repoId);

    /** 当前已人工确认的最高版本档案（推理基线）。 */
    Optional<RepoProfile> findFirstByRepoIdAndHumanConfirmedTrueOrderByVersionDesc(Long repoId);

    List<RepoProfile> findByRepoIdAndHumanConfirmedTrue(Long repoId);

    long countByRepoId(Long repoId);

    void deleteByRepoId(Long repoId);
}
