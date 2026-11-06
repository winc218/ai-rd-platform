package com.bank.aird.repository;

import com.bank.aird.entity.RepoLeader;
import com.bank.aird.enums.LeaderSource;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 仓库级牵头人仓储（3 级取值来源）。
 */
public interface RepoLeaderRepository extends JpaRepository<RepoLeader, Long> {

    List<RepoLeader> findByRepoId(Long repoId);

    Optional<RepoLeader> findFirstByRepoIdAndManualOverrideTrueOrderByUpdatedAtDesc(Long repoId);

    Optional<RepoLeader> findFirstByRepoIdAndSourceOrderByMatchScoreDesc(Long repoId, LeaderSource source);

    void deleteByRepoId(Long repoId);
}
