package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoLeader;
import com.bank.aird.enums.LeaderSource;
import com.bank.aird.repository.RepoLeaderRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.AuditLogService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 仓库级牵头人服务（3 级取值，对齐 07 §16.1 / §15.2.2 / PRD §4L.3）。
 *
 * <p><b>取值优先级</b>：① 故事级 {@code STORY}（多故事取 {@code matchScore} 最高者）→
 * ② 仓库级 {@code REPO}（可人工指定 {@code manualOverride=true}；未指定时默认取 {@code Repo.ownerId}）→
 * ③ 需求级 {@code REQ}；<b>三者皆空 → 抛 {@link IdentityUnresolvedException} 阻断</b>。</p>
 *
 * <p><b>人工指定优先</b>：{@code manualOverride=true} 的记录<b>直接覆盖</b>自动解析。</p>
 */
@Service
public class RepoLeaderService {

    private final RepoLeaderRepository repoLeaderRepository;
    private final RepoRepository repoRepository;
    private final UserRepository userRepository;
    private final AuditLogService auditLogService;
    private final IdGenerator idGenerator;

    public RepoLeaderService(RepoLeaderRepository repoLeaderRepository,
                             RepoRepository repoRepository,
                             UserRepository userRepository,
                             AuditLogService auditLogService,
                             IdGenerator idGenerator) {
        this.repoLeaderRepository = repoLeaderRepository;
        this.repoRepository = repoRepository;
        this.userRepository = userRepository;
        this.auditLogService = auditLogService;
        this.idGenerator = idGenerator;
    }

    /**
     * 解析指定仓库的牵头人（3 级取值 + 人工指定覆盖）。
     *
     * @param repoId        仓库
     * @param requirementId 需求（用于 REQ/STORY 级作用域过滤；可空）
     * @return 牵头人解析结果（含来源 + 是否人工指定 + 命中得分 + 命中的行 id）
     * @throws IdentityUnresolvedException 三级皆空
     */
    public LeaderResolution resolve(Long repoId, Long requirementId) {
        if (repoId == null) {
            throw new IdentityUnresolvedException("未指定仓库，无法解析牵头人");
        }
        List<RepoLeader> rows = repoLeaderRepository.findByRepoId(repoId);

        // ① 人工指定（manualOverride=true 直接覆盖自动解析）
        Optional<RepoLeader> manual = rows.stream()
                .filter(r -> Boolean.TRUE.equals(r.getManualOverride()))
                .filter(r -> scopeMatches(r, requirementId))
                .max(Comparator.comparing(RepoLeader::getUpdatedAt,
                        Comparator.nullsLast(Comparator.naturalOrder())));
        if (manual.isPresent()) {
            return toResolution(manual.get());
        }

        // ② 故事级牵头人（多故事取 matchScore 最高者）
        Optional<RepoLeader> story = rows.stream()
                .filter(r -> r.getSource() == LeaderSource.STORY)
                .filter(r -> scopeMatches(r, requirementId))
                .max(Comparator.comparing(RepoLeader::getMatchScore,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(RepoLeader::getUpdatedAt,
                                Comparator.nullsLast(Comparator.naturalOrder())));
        if (story.isPresent()) {
            return toResolution(story.get());
        }

        // ③ 仓库级牵头人（可人工指定；未指定时默认取 Repo.ownerId）
        Optional<RepoLeader> repoLevel = rows.stream()
                .filter(r -> r.getSource() == LeaderSource.REPO)
                .filter(r -> scopeMatches(r, requirementId))
                .max(Comparator.comparing(RepoLeader::getUpdatedAt,
                        Comparator.nullsLast(Comparator.naturalOrder())));
        if (repoLevel.isPresent()) {
            return toResolution(repoLevel.get());
        }
        Repo repo = repoRepository.findById(repoId).orElse(null);
        if (repo != null && repo.getOwnerId() != null) {
            // 合成仓库级默认牵头人（Repo.ownerId 作为 REPO 级默认来源；不落库）
            return new LeaderResolution(null, repo.getOwnerId(), LeaderSource.REPO, false, null);
        }

        // ④ 需求级牵头人（兜底）
        Optional<RepoLeader> reqLevel = rows.stream()
                .filter(r -> r.getSource() == LeaderSource.REQ)
                .filter(r -> scopeMatches(r, requirementId))
                .max(Comparator.comparing(RepoLeader::getUpdatedAt,
                        Comparator.nullsLast(Comparator.naturalOrder())));
        if (reqLevel.isPresent()) {
            return toResolution(reqLevel.get());
        }

        throw new IdentityUnresolvedException("该仓库未指定牵头人，请先指定");
    }

    /** 列出该仓库全部牵头人记录（含来源与是否人工指定）。 */
    public List<RepoLeader> list(Long repoId) {
        return repoLeaderRepository.findByRepoId(repoId);
    }

    /**
     * 人工指定仓库级牵头人（{@code manualOverride=true}，直接覆盖自动解析）。
     *
     * @param repoId       仓库
     * @param leaderId     牵头人（{@code User.id}，须存在）
     * @param requirementId 需求级作用域（可空）
     * @param userStoryId  故事级作用域（可空）
     * @param operatorId   操作人（留痕）
     */
    @Transactional
    public RepoLeader assign(Long repoId, Long leaderId, Long requirementId, Long userStoryId,
                             Long operatorId) {
        if (leaderId == null) {
            throw new BusinessException(400, "牵头人不能为空");
        }
        if (userRepository.findById(leaderId).isEmpty()) {
            throw BusinessException.notFound("牵头人不存在: " + leaderId);
        }
        repoRepository.findById(repoId)
                .orElseThrow(() -> BusinessException.notFound("仓库不存在: " + repoId));

        RepoLeader row = repoLeaderRepository.findByRepoId(repoId).stream()
                .filter(r -> Boolean.TRUE.equals(r.getManualOverride()))
                .filter(r -> Objects.equals(r.getRequirementId(), requirementId))
                .findFirst()
                .orElse(null);
        boolean created = false;
        if (row == null) {
            row = new RepoLeader();
            row.setId(idGenerator.nextId());
            row.setRepoId(repoId);
            row.setRequirementId(requirementId);
            row.setSource(LeaderSource.REPO);
            row.setManualOverride(true);
            row.setCreatedBy(operatorId);
            row.setCreatedAt(Instant.now());
            created = true;
        }
        row.setLeaderId(leaderId);
        row.setUserStoryId(userStoryId);
        row.setUpdatedAt(Instant.now());
        repoLeaderRepository.save(row);

        auditLogService.log(requirementId, operatorId, "SYSTEM", created ? "REPO_LEADER_ASSIGN" : "REPO_LEADER_UPDATE",
                null, null, Map.of("repoId", repoId, "leaderId", leaderId,
                        "manualOverride", true, "rowId", row.getId()));
        return row;
    }

    /**
     * 移除人工指定（回退自动解析，对齐 07 §21.2 接口 51）。
     *
     * @param repoId      仓库
     * @param leaderRowId 牵头人行 id
     */
    @Transactional
    public void remove(Long repoId, Long leaderRowId) {
        RepoLeader row = repoLeaderRepository.findById(leaderRowId)
                .orElseThrow(() -> BusinessException.notFound("牵头人记录不存在: " + leaderRowId));
        if (!Objects.equals(row.getRepoId(), repoId)) {
            throw BusinessException.conflict("牵头人记录不属于该仓库");
        }
        repoLeaderRepository.delete(row);
        auditLogService.log(row.getRequirementId(), null, "SYSTEM", "REPO_LEADER_REMOVE",
                null, null, Map.of("repoId", repoId, "rowId", leaderRowId, "leaderId", row.getLeaderId()));
    }

    private boolean scopeMatches(RepoLeader r, Long requirementId) {
        return r.getRequirementId() == null || Objects.equals(r.getRequirementId(), requirementId);
    }

    private LeaderResolution toResolution(RepoLeader r) {
        return new LeaderResolution(r.getId(), r.getLeaderId(), r.getSource(),
                Boolean.TRUE.equals(r.getManualOverride()), r.getMatchScore());
    }

    /**
     * 牵头人解析结果。
     *
     * @param rowId          命中的 {@code RepoLeader.id}（{@code Repo.ownerId} 合成时为 {@code null}）
     * @param leaderId       牵头人
     * @param source         取值来源
     * @param manualOverride 是否人工指定
     * @param matchScore     命中的关联度得分（可空）
     */
    public record LeaderResolution(Long rowId, Long leaderId, LeaderSource source,
                                   boolean manualOverride, BigDecimal matchScore) {
    }
}
