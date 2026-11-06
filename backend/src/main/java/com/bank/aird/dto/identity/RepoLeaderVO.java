package com.bank.aird.dto.identity;

import com.bank.aird.entity.RepoLeader;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 仓库级牵头人视图（对齐 07 §21.2 接口 49）。
 */
public record RepoLeaderVO(
        Long id,
        Long repoId,
        Long requirementId,
        Long userStoryId,
        Long leaderId,
        String leaderName,
        String source,
        String sourceLabel,
        boolean manualOverride,
        BigDecimal matchScore,
        Long createdBy,
        Instant createdAt,
        Instant updatedAt) {

    public static RepoLeaderVO of(RepoLeader l, String leaderName) {
        return new RepoLeaderVO(l.getId(), l.getRepoId(), l.getRequirementId(), l.getUserStoryId(),
                l.getLeaderId(), leaderName, l.getSource() == null ? null : l.getSource().name(),
                l.getSource() == null ? null : l.getSource().getLabel(),
                Boolean.TRUE.equals(l.getManualOverride()), l.getMatchScore(), l.getCreatedBy(),
                l.getCreatedAt(), l.getUpdatedAt());
    }
}
