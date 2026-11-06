package com.bank.aird.repository;

import com.bank.aird.entity.ReqRepoLink;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 需求 ↔ 仓库关联仓储（需求级粗定）。
 */
public interface ReqRepoLinkRepository extends JpaRepository<ReqRepoLink, Long> {

    List<ReqRepoLink> findByRequirementId(Long requirementId);

    Optional<ReqRepoLink> findByRequirementIdAndRepoId(Long requirementId, Long repoId);

    Optional<ReqRepoLink> findByIdAndRequirementId(Long id, Long requirementId);

    long countByRequirementId(Long requirementId);

    boolean existsByRepoId(Long repoId);

    void deleteByRequirementId(Long requirementId);
}
