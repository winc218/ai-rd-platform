package com.bank.aird.service.claim;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.config.ClaimConfig;
import com.bank.aird.dto.claim.ClaimDetailVO;
import com.bank.aird.dto.claim.RequirementClaimsVO;
import com.bank.aird.entity.CodeClaimRecord;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.MrApprovalRecord;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.CodeClaimRecordRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.MrApprovalRecordRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.StageConfirmService;
import com.bank.aird.service.StateMachineService;
import com.bank.aird.service.identity.IdentityUnresolvedException;
import com.bank.aird.service.identity.RepoLeaderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 认领主服务（对齐 07 §18 / §16.7.2）。
 *
 * <p><b>卡点定位</b>：代码评审环节（阶段⑤ {@code CODE_GEN_REVIEW} 尾段，历史编号卡点⑥）的人工卡点，
 * 由牵头人在 <b>GitLab approve</b> 触发、平台<b>回查感知</b>（<b>平台不暴露 approve 按钮</b>）。</p>
 *
 * <p><b>感知双通道</b>（§18.4）：webhook 事件驱动（优先）+ 定时轮询兜底（{@link MrApprovalPoller}）；
 * 命中后写 {@code MrApprovalRecord} + {@code CodeClaimRecord(CLAIMED)} + {@code CodeGenTask.claimed}，
 * 并<b>内部调用</b> {@link StageConfirmService#confirmCodeReviewApprove} 留痕；再由
 * {@link StateMachineService} 的 {@link ClaimGate} 在<b>全部仓库认领</b>后放行进入阶段⑥。</p>
 *
 * <p><b>归属校验</b>（§18.7 / #57=A）：approve 人须 = 牵头人本人，否则 {@code CLAIM_EXCEPTION}。</p>
 */
@Service
public class CodeGenClaimService {

    private static final Logger log = LoggerFactory.getLogger(CodeGenClaimService.class);

    /** 感知来源：webhook 事件驱动。 */
    public static final String SRC_WEBHOOK = "WEBHOOK";
    /** 感知来源：定时轮询兜底。 */
    public static final String SRC_POLLING = "POLLING";
    /** 感知来源：手动触发。 */
    public static final String SRC_MANUAL = "MANUAL";

    private final CodeGenTaskRepository codeGenTaskRepository;
    private final CodeClaimRecordRepository codeClaimRecordRepository;
    private final MrApprovalRecordRepository mrApprovalRecordRepository;
    private final RequirementRepository requirementRepository;
    private final UserRepository userRepository;
    private final GitLabSyncService gitLabSyncService;
    private final StageConfirmService stageConfirmService;
    private final StateMachineService stateMachineService;
    private final RepoLeaderService repoLeaderService;
    private final ClaimGate claimGate;
    private final ClaimConfig claimConfig;
    private final AuditLogService auditLogService;
    private final IdGenerator idGenerator;

    public CodeGenClaimService(CodeGenTaskRepository codeGenTaskRepository,
                               CodeClaimRecordRepository codeClaimRecordRepository,
                               MrApprovalRecordRepository mrApprovalRecordRepository,
                               RequirementRepository requirementRepository,
                               UserRepository userRepository,
                               GitLabSyncService gitLabSyncService,
                               StageConfirmService stageConfirmService,
                               StateMachineService stateMachineService,
                               RepoLeaderService repoLeaderService,
                               ClaimGate claimGate,
                               ClaimConfig claimConfig,
                               AuditLogService auditLogService,
                               IdGenerator idGenerator) {
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.codeClaimRecordRepository = codeClaimRecordRepository;
        this.mrApprovalRecordRepository = mrApprovalRecordRepository;
        this.requirementRepository = requirementRepository;
        this.userRepository = userRepository;
        this.gitLabSyncService = gitLabSyncService;
        this.stageConfirmService = stageConfirmService;
        this.stateMachineService = stateMachineService;
        this.repoLeaderService = repoLeaderService;
        this.claimGate = claimGate;
        this.claimConfig = claimConfig;
        this.auditLogService = auditLogService;
        this.idGenerator = idGenerator;
    }

    // ---------- 进入认领卡点（建 MR 后） ----------

    /**
     * 进入认领卡点（对齐 07 §18.2：建 MR 成功后由模式A/B 调用）。
     *
     * <p>置 {@code claimStatus=WAIT_APPROVE}、记 {@code approveWaitingSince}、创建/更新
     * {@code CodeClaimRecord}；「等待牵头人 approve 认领」待办由 {@code TodoService} 聚合呈现。</p>
     */
    @Transactional
    public ClaimDetailVO enterClaimGate(Long taskId) {
        CodeGenTask task = getOrThrow(taskId);
        if (task.getClaimStatus() == ClaimStatus.CLAIMED || task.getClaimStatus() == ClaimStatus.TERMINATED) {
            return detail(taskId);
        }
        Instant now = Instant.now();
        task.setClaimStatus(ClaimStatus.WAIT_APPROVE);
        if (task.getApproveWaitingSince() == null) {
            task.setApproveWaitingSince(now);
        }
        task.setClaimed(false);
        if (task.getLeaderId() == null) {
            task.setLeaderId(resolveLeaderIdQuietly(task));
        }
        task.setUpdatedAt(now);
        codeGenTaskRepository.save(task);

        CodeClaimRecord record = getOrCreateClaimRecord(task);
        record.setClaimStatus(ClaimStatus.WAIT_APPROVE);
        record.setMrIid(task.getMrIid());
        record.setMrUrl(task.getMrUrl());
        record.setApproveStateRaw("unapproved");
        codeClaimRecordRepository.save(record);

        auditLogService.log(task.getRequirementId(), null, "SYSTEM", "CLAIM_WAIT_APPROVE",
                null, ClaimStatus.WAIT_APPROVE.name(),
                Map.of("taskId", taskId, "repoId", String.valueOf(task.getRepoId()),
                        "mrIid", String.valueOf(task.getMrIid())));
        // 双通道感知兜底：进入卡点即尝试一次回查（webhook 若漏，轮询也会扫）
        return detail(taskId);
    }

    // ---------- 双通道感知入口 ----------

    /** webhook 事件驱动入口（对齐 07 §18.4 路径1，接口 64）。 */
    @Transactional
    public ClaimDetailVO onMrApprovalEvent(Long repoId, String mrIid, String detectSource) {
        if (mrIid == null || mrIid.isBlank()) {
            throw new BusinessException(400, "mr_iid 不能为空");
        }
        CodeGenTask task = codeGenTaskRepository.findFirstByRepoIdAndMrIid(repoId, mrIid)
                .orElseThrow(() -> BusinessException.notFound(
                        "未找到对应 MR 的代码生成任务：repoId=" + repoId + ", mrIid=" + mrIid));
        return refreshClaim(task.getId(), detectSource == null ? SRC_WEBHOOK : detectSource);
    }

    /** 手动/轮询回查认领状态（对齐 07 §18.4，接口 57）。 */
    @Transactional
    public ClaimDetailVO refreshClaim(Long taskId, String detectSource) {
        String source = detectSource == null ? SRC_MANUAL : detectSource;
        CodeGenTask task = getOrThrow(taskId);
        // 幂等：已认领 / 已终止 不再处理
        if (task.getClaimStatus() == ClaimStatus.CLAIMED || task.getClaimStatus() == ClaimStatus.TERMINATED) {
            return detail(taskId);
        }
        if (task.getMrIid() == null || task.getMrIid().isBlank()) {
            return detail(taskId);
        }
        // 未进入认领卡点则先补记
        if (task.getClaimStatus() == null) {
            task.setClaimStatus(ClaimStatus.WAIT_APPROVE);
        }
        GitLabSyncService.MrApprovalResult result =
                gitLabSyncService.verifyMrApproval(task.getRepoId(), task.getMrIid());
        if (!result.supported()) {
            // 无法读取 approval 状态（网络/权限）：保持等待，不误判为异常
            log.warn("任务 {} 的 MR {} approve 状态不可读，保持等待", taskId, task.getMrIid());
            return detail(taskId);
        }
        if (!result.approved()) {
            // 仍为 unapproved → 继续等待（不写记录，避免轮询噪声）
            return detail(taskId);
        }

        User leader = resolveLeader(task);
        boolean matched = isApproverMatched(result.approvedBy(), leader);

        // 【P2-2】双通道并发去重：webhook 与轮询真并发命中同一 MR 时，按 (taskId, mrIid, approver) 去重，
        // 仅保留首条回查记录；重复者直接返回（transition 由状态机守卫保护，记录不再重复追加）。
        String dedupKey = approvalDedupKey(task.getId(), task.getMrIid(), result.approvedBy());
        if (mrApprovalRecordRepository.existsByDedupKey(dedupKey)) {
            log.debug("approve 回查记录已存在（双通道并发去重），跳过重复写：task={} mr={}",
                    taskId, task.getMrIid());
            return detail(taskId);
        }

        // 写 approve 回查记录（只追加不可改）
        MrApprovalRecord approvalRecord = new MrApprovalRecord();
        approvalRecord.setId(idGenerator.nextId());
        approvalRecord.setCodeGenTaskId(task.getId());
        approvalRecord.setMrIid(task.getMrIid());
        approvalRecord.setApproveStateRaw(result.stateRaw());
        approvalRecord.setApproversJson(JsonUtil.toJson(result.approvedBy()));
        approvalRecord.setApprovalMatched(matched);
        approvalRecord.setMatchedApproverUserId(matched && leader != null ? leader.getId() : null);
        approvalRecord.setDetectSource(source);
        approvalRecord.setDedupKey(dedupKey);
        approvalRecord.setDetectedAt(Instant.now());
        CodeClaimRecord claimRecord = getOrCreateClaimRecord(task);
        approvalRecord.setClaimRecordId(claimRecord.getId());
        try {
            mrApprovalRecordRepository.saveAndFlush(approvalRecord);
        } catch (DataIntegrityViolationException e) {
            // 真并发下唯一键冲突 → 视为已由另一通道写入，跳过（幂等）
            log.debug("approve 回查记录唯一键冲突（双通道并发），跳过：{}", dedupKey);
            return detail(taskId);
        }

        if (matched) {
            confirmClaim(task, claimRecord, leader, result);
        } else {
            markException(task, claimRecord, leader, result);
        }
        return detail(taskId);
    }

    // ---------- 异常处置 ----------

    /** 管理员异常处置（{@code REWAIT} / {@code TERMINATE}，留痕，对齐 07 §18.2 / 接口 59）。 */
    @Transactional
    public ClaimDetailVO disposeException(Long taskId, String action, String comment,
                                          Long operatorId, String operatorName) {
        CodeGenTask task = getOrThrow(taskId);
        String act = action == null ? "" : action.trim().toUpperCase(Locale.ROOT);
        CodeClaimRecord record = getOrCreateClaimRecord(task);
        switch (act) {
            case "REWAIT" -> {
                task.setClaimStatus(ClaimStatus.WAIT_APPROVE);
                task.setClaimed(false);
                task.setApproveWaitingSince(Instant.now());
                task.setUpdatedAt(Instant.now());
                record.setClaimStatus(ClaimStatus.WAIT_APPROVE);
                record.setExceptionReason(null);
                auditLogService.log(task.getRequirementId(), operatorId, operatorName,
                        "CLAIM_EXCEPTION_REWAIT", ClaimStatus.CLAIM_EXCEPTION.name(),
                        ClaimStatus.WAIT_APPROVE.name(),
                        Map.of("taskId", taskId, "comment", comment == null ? "" : comment));
            }
            case "TERMINATE" -> {
                task.setClaimStatus(ClaimStatus.TERMINATED);
                task.setUpdatedAt(Instant.now());
                record.setClaimStatus(ClaimStatus.TERMINATED);
                auditLogService.log(task.getRequirementId(), operatorId, operatorName,
                        "CLAIM_EXCEPTION_TERMINATE", ClaimStatus.CLAIM_EXCEPTION.name(),
                        ClaimStatus.TERMINATED.name(),
                        Map.of("taskId", taskId, "comment", comment == null ? "" : comment));
            }
            default -> throw new BusinessException(400, "非法处置动作：" + action + "（合法值：REWAIT / TERMINATE）");
        }
        codeGenTaskRepository.save(task);
        codeClaimRecordRepository.save(record);
        return detail(taskId);
    }

    // ---------- 查询 ----------

    /** 认领详情（接口 55）。 */
    public ClaimDetailVO detail(Long taskId) {
        CodeGenTask task = getOrThrow(taskId);
        CodeClaimRecord record = codeClaimRecordRepository.findByCodeGenTaskId(taskId).orElse(null);
        return ClaimDetailVO.of(task, record, null, nameOf(task.getClaimedBy()), nameOf(task.getLeaderId()));
    }

    /** 需求下各仓库认领汇总（接口 56）。 */
    public RequirementClaimsVO claimsOfRequirement(Long requirementId) {
        List<CodeGenTask> tasks = codeGenTaskRepository.findByRequirementId(requirementId);
        List<ClaimDetailVO> claims = new ArrayList<>();
        int claimed = 0;
        for (CodeGenTask t : tasks) {
            CodeClaimRecord record = codeClaimRecordRepository.findByCodeGenTaskId(t.getId()).orElse(null);
            claims.add(ClaimDetailVO.of(t, record, null, nameOf(t.getClaimedBy()), nameOf(t.getLeaderId())));
            if (Boolean.TRUE.equals(t.getClaimed())) {
                claimed++;
            }
        }
        int total = tasks.size();
        return new RequirementClaimsVO(requirementId, claims, total, claimed, total - claimed,
                claimConfig.isRequireAllRepos(), claimGate.isSatisfied(requirementId));
    }

    /** approve 回查记录（接口 58，倒序）。 */
    public List<MrApprovalRecord> approvalRecords(Long taskId) {
        getOrThrow(taskId);
        return mrApprovalRecordRepository.findByCodeGenTaskIdOrderByDetectedAtDesc(taskId);
    }

    /** 未认领超时筛选（接口 62，运营排查）。 */
    public List<CodeGenTask> pendingClaims(int minWaitDays) {
        List<CodeGenTask> all = codeGenTaskRepository.findByClaimStatus(ClaimStatus.WAIT_APPROVE);
        long threshold = Math.max(0, minWaitDays) * 86_400_000L;
        List<CodeGenTask> result = new ArrayList<>();
        for (CodeGenTask t : all) {
            if (t.getApproveWaitingSince() == null) {
                continue;
            }
            long waited = java.time.Duration.between(t.getApproveWaitingSince(), Instant.now()).toMillis();
            if (waited >= threshold) {
                result.add(t);
            }
        }
        return result;
    }

    /** 等待天数（供视图）。 */
    public long waitDays(CodeGenTask task) {
        return task.getApproveWaitingSince() == null ? 0L
                : java.time.Duration.between(task.getApproveWaitingSince(), Instant.now()).toDays();
    }

    // ---------- 内部 ----------

    private void confirmClaim(CodeGenTask task, CodeClaimRecord claimRecord, User leader,
                              GitLabSyncService.MrApprovalResult result) {
        Instant now = Instant.now();
        task.setClaimStatus(ClaimStatus.CLAIMED);
        task.setClaimed(true);
        task.setClaimedBy(leader.getId());
        task.setLeaderId(leader.getId());
        task.setApprovedAt(now);
        task.setUpdatedAt(now);
        codeGenTaskRepository.save(task);

        claimRecord.setClaimStatus(ClaimStatus.CLAIMED);
        claimRecord.setApproveStateRaw(result.stateRaw());
        claimRecord.setApproverUserId(leader.getId());
        claimRecord.setApproverGitAccount(firstOrNull(result.approvedBy()));
        claimRecord.setApprovedAt(now);
        claimRecord.setClaimedBy(leader.getId());
        claimRecord.setClaimedAt(now);
        claimRecord.setExceptionReason(null);
        codeClaimRecordRepository.save(claimRecord);

        // 卡点⑥ 通过 = 认领完成：内部调用 StageConfirmService 留痕（平台不暴露 approve 按钮）
        stageConfirmService.confirmCodeReviewApprove(task.getRequirementId(), task.getId(), leader,
                "回查感知牵头人 GitLab approve：" + firstOrNull(result.approvedBy()));

        // 回填 Reviewed-by（MR 描述；Mock 下模拟）
        gitLabSyncService.backfillReviewedBy(task.getRepoId(), task.getMrIid(),
                leader.getGitName() == null ? leader.getName() : leader.getGitName(),
                leader.getGitEmail());

        auditLogService.log(task.getRequirementId(), leader.getId(), leader.getName(), "CLAIM_CONFIRMED",
                ClaimStatus.WAIT_APPROVE.name(), ClaimStatus.CLAIMED.name(),
                Map.of("taskId", task.getId(), "repoId", String.valueOf(task.getRepoId()),
                        "mrIid", String.valueOf(task.getMrIid()),
                        "approver", String.valueOf(firstOrNull(result.approvedBy()))));

        // ClaimGate 放行：全部仓库认领 → 自动进入 8 阶段⑥ UNIT_TEST_VERIFY
        tryAdvanceToUnitTest(task);
    }

    private void markException(CodeGenTask task, CodeClaimRecord claimRecord, User leader,
                               GitLabSyncService.MrApprovalResult result) {
        String reason;
        if (leader == null) {
            reason = "无法识别牵头人，approve 归属校验失败";
        } else if (result.approvedBy() == null || result.approvedBy().isEmpty()) {
            reason = "已 approve 但无法识别 approve 人";
        } else {
            reason = "approve 人非牵头人（实际：" + String.join(",", result.approvedBy())
                    + "；应为：" + leader.getName() + "）";
        }
        task.setClaimStatus(ClaimStatus.CLAIM_EXCEPTION);
        task.setUpdatedAt(Instant.now());
        codeGenTaskRepository.save(task);
        claimRecord.setClaimStatus(ClaimStatus.CLAIM_EXCEPTION);
        claimRecord.setApproveStateRaw(result.stateRaw());
        claimRecord.setExceptionReason(reason);
        codeClaimRecordRepository.save(claimRecord);
        auditLogService.log(task.getRequirementId(), null, "SYSTEM", "CLAIM_EXCEPTION",
                ClaimStatus.WAIT_APPROVE.name(), ClaimStatus.CLAIM_EXCEPTION.name(),
                Map.of("taskId", task.getId(), "reason", reason,
                        "approvers", String.valueOf(result.approvedBy())));
    }

    /** 卡点⑥通过后尝试放行进入阶段⑥（其余仓库未认领时静默等待）。 */
    private void tryAdvanceToUnitTest(CodeGenTask task) {
        Requirement requirement = requirementRepository.findById(task.getRequirementId()).orElse(null);
        if (requirement == null || requirement.getStatus() != RequirementStatus.CODE_GEN_REVIEWING) {
            return;
        }
        try {
            stateMachineService.transition(requirement, RequirementStatus.UNIT_TEST_VERIFYING,
                    null, "AI", "CLAIM_RELEASED", "全部涉及仓库已认领，放行进入阶段⑥单测生成验证");
        } catch (ClaimBlockedException e) {
            // 其他仓库尚未认领 → 保持等待（多仓库严格门槛 #59=A）
            log.info("任务 {} 已认领，但需求 {} 仍未满足全仓库门槛：{}",
                    task.getId(), task.getRequirementId(), e.getMessage());
        } catch (BusinessException e) {
            log.warn("任务 {} 认领后放行阶段⑥失败：{}", task.getId(), e.getMessage());
        }
    }

    private Long resolveLeaderIdQuietly(CodeGenTask task) {
        try {
            RepoLeaderService.LeaderResolution leader =
                    repoLeaderService.resolve(task.getRepoId(), task.getRequirementId());
            return leader.leaderId();
        } catch (IdentityUnresolvedException e) {
            return null;
        }
    }

    private User resolveLeader(CodeGenTask task) {
        if (task.getLeaderId() != null) {
            User u = userRepository.findById(task.getLeaderId()).orElse(null);
            if (u != null) {
                return u;
            }
        }
        Long leaderId = resolveLeaderIdQuietly(task);
        if (leaderId == null) {
            return null;
        }
        task.setLeaderId(leaderId);
        return userRepository.findById(leaderId).orElse(null);
    }

    private boolean isApproverMatched(List<String> approvers, User leader) {
        if (approvers == null || approvers.isEmpty() || leader == null) {
            return false;
        }
        return approvers.stream().anyMatch(a -> matchesLeader(a, leader));
    }

    private boolean matchesLeader(String approver, User leader) {
        String a = approver == null ? null : approver.trim().toLowerCase(Locale.ROOT);
        if (a == null || a.isEmpty()) {
            return false;
        }
        return eq(a, leader.getGitAccountRef()) || eq(a, leader.getUsername())
                || eq(a, leader.getGitEmail()) || eq(a, leader.getGitName());
    }

    private boolean eq(String normalized, String candidate) {
        return candidate != null && normalized.equals(candidate.trim().toLowerCase(Locale.ROOT));
    }

    private String firstOrNull(List<String> list) {
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    /**
     * approve 回查记录去重键（P2-2）：{@code sha256(taskId|mrIid|approvers)}（approvers 排序后拼接，稳定可复现）。
     */
    private String approvalDedupKey(Long taskId, String mrIid, List<String> approvers) {
        List<String> sorted = approvers == null ? List.of()
                : approvers.stream().filter(Objects::nonNull).sorted().toList();
        return sha256(taskId + "|" + mrIid + "|" + String.join(",", sorted));
    }

    private String sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 算法不可用", e);
        }
    }

    private String nameOf(Long userId) {
        if (userId == null) {
            return null;
        }
        return userRepository.findById(userId).map(User::getName).orElse(null);
    }

    private CodeClaimRecord getOrCreateClaimRecord(CodeGenTask task) {
        return codeClaimRecordRepository.findByCodeGenTaskId(task.getId()).orElseGet(() -> {
            CodeClaimRecord record = new CodeClaimRecord();
            record.setId(idGenerator.nextId());
            record.setCodeGenTaskId(task.getId());
            record.setRequirementId(task.getRequirementId());
            record.setRepoId(task.getRepoId());
            record.setMrIid(task.getMrIid());
            record.setMrUrl(task.getMrUrl());
            record.setClaimStatus(ClaimStatus.WAIT_APPROVE);
            return codeClaimRecordRepository.save(record);
        });
    }

    public CodeGenTask getOrThrow(Long taskId) {
        return codeGenTaskRepository.findById(taskId)
                .orElseThrow(() -> BusinessException.notFound("代码生成任务不存在: " + taskId));
    }

    /** 未认领任务（供巡检/视图）。 */
    public List<CodeGenTask> unclaimedByRequirement(Long requirementId) {
        return claimGate.unclaimedTasks(requirementId);
    }
}
