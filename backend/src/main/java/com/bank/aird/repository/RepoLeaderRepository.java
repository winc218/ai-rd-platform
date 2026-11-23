package com.bank.aird.repository;

import com.bank.aird.entity.RepoLeader;
import com.bank.aird.enums.LeaderSource;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 仓库级牵头人仓储（3 级取值来源）。
 */
public interface RepoLeaderRepository extends JpaRepository<RepoLeader, Long> {

    List<RepoLeader> findByRepoId(Long repoId);

    /**
     * 挂在某个需求上的牵头人行（{@code requirement_id = 该需求}）。
     *
     * <p>报告上传的归属判定要用：需求级/故事级牵头人都是「与该需求有关的人」。</p>
     */
    List<RepoLeader> findByRequirementId(Long requirementId);

    /**
     * 一组仓库上的<b>仓库级</b>牵头人行（{@code requirement_id is null} 且 {@code source=REPO}）。
     *
     * <p>为什么必须限定 {@code requirementId is null}：仓库级牵头人表达的是「这个仓库归谁」，
     * 与某一次需求无关；带上 requirementId 的行是「这个需求在这仓库的牵头人」，语义不同。</p>
     */
    List<RepoLeader> findByRepoIdInAndRequirementIdIsNullAndSource(Collection<Long> repoIds,
                                                                  LeaderSource source);

    Optional<RepoLeader> findFirstByRepoIdAndManualOverrideTrueOrderByUpdatedAtDesc(Long repoId);

    Optional<RepoLeader> findFirstByRepoIdAndSourceOrderByMatchScoreDesc(Long repoId, LeaderSource source);

    void deleteByRepoId(Long repoId);
}
