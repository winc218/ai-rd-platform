package com.bank.aird.service.claim;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.CacheService;
import com.bank.aird.config.ClaimConfig;
import com.bank.aird.entity.ClaimRemindRecord;
import com.bank.aird.entity.CodeClaimRecord;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.User;
import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.repository.ClaimRemindRecordRepository;
import com.bank.aird.repository.CodeClaimRecordRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.identity.IdentityUnresolvedException;
import com.bank.aird.service.identity.RepoLeaderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 催办提醒服务（对齐 07 §19）。
 *
 * <p>触发：{@code claimStatus=WAIT_APPROVE} 且 {@code now - approveWaitingSince ≥ N 天}
 * （{@code app.codegen.claim-remind-days}，默认 2）。渠道：站内 + 邮件（IM 可配），抄送管理员。</p>
 *
 * <p><b>幂等去重（§19.3 关键）</b>：去重键 {@code task:{id}:round:{n}:channel:{c}}（自动）/
 * {@code task:{id}:manual:{n}:channel:{c}}（手动，独立轮次）——同任务同轮次同渠道只发一次；
 * DB {@code dedup_key} 唯一约束 + Redis 二次去重（{@code claim:remind:{dedupKey}}）。</p>
 *
 * <p>认领完成（{@code CLAIMED}）/ 终止 → 自动停止。</p>
 */
@Service
public class ClaimReminderService {

    private static final Logger log = LoggerFactory.getLogger(ClaimReminderService.class);

    /** Redis 去重键前缀。 */
    private static final String REDIS_PREFIX = "claim:remind:";
    /** 手动催办轮次标记（区别于自动轮次）。 */
    private static final String MANUAL_MARK = ":manual:";

    private final CodeGenTaskRepository codeGenTaskRepository;
    private final CodeClaimRecordRepository codeClaimRecordRepository;
    private final ClaimRemindRecordRepository claimRemindRecordRepository;
    private final UserRepository userRepository;
    private final RepoLeaderService repoLeaderService;
    private final ClaimNotifier claimNotifier;
    private final ClaimConfig claimConfig;
    private final CacheService cacheService;
    private final AuditLogService auditLogService;
    private final IdGenerator idGenerator;

    public ClaimReminderService(CodeGenTaskRepository codeGenTaskRepository,
                                CodeClaimRecordRepository codeClaimRecordRepository,
                                ClaimRemindRecordRepository claimRemindRecordRepository,
                                UserRepository userRepository,
                                RepoLeaderService repoLeaderService,
                                ClaimNotifier claimNotifier,
                                ClaimConfig claimConfig,
                                CacheService cacheService,
                                AuditLogService auditLogService,
                                IdGenerator idGenerator) {
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.codeClaimRecordRepository = codeClaimRecordRepository;
        this.claimRemindRecordRepository = claimRemindRecordRepository;
        this.userRepository = userRepository;
        this.repoLeaderService = repoLeaderService;
        this.claimNotifier = claimNotifier;
        this.claimConfig = claimConfig;
        this.cacheService = cacheService;
        this.auditLogService = auditLogService;
        this.idGenerator = idGenerator;
    }

    /** 自动催办（幂等；由 {@link ClaimReminderScheduler} 调用）。 */
    @Transactional
    public List<ClaimRemindRecord> remindAuto(Long taskId) {
        return doRemind(taskId, false, null, "SYSTEM");
    }

    /** 手动催办一次（接口 60，独立轮次）。 */
    @Transactional
    public List<ClaimRemindRecord> remindManual(Long taskId, Long operatorId, String operatorName) {
        return doRemind(taskId, true, operatorId, operatorName == null ? "SYSTEM" : operatorName);
    }

    /** 催办记录（接口 61）。 */
    public List<ClaimRemindRecord> records(Long taskId) {
        getOrThrow(taskId);
        return claimRemindRecordRepository.findByCodeGenTaskId(taskId);
    }

    /** 满足催办阈值（{@code WAIT_APPROVE} 且等待 ≥ N 天）的任务。 */
    public List<CodeGenTask> dueTasks() {
        List<CodeGenTask> waiting = codeGenTaskRepository.findByClaimStatus(ClaimStatus.WAIT_APPROVE);
        long threshold = claimConfig.remindThresholdMs();
        List<CodeGenTask> due = new ArrayList<>();
        for (CodeGenTask t : waiting) {
            if (t.getApproveWaitingSince() == null) {
                continue;
            }
            long waited = Duration.between(t.getApproveWaitingSince(), Instant.now()).toMillis();
            if (waited >= threshold) {
                due.add(t);
            }
        }
        return due;
    }

    // ---------- 内部 ----------

    private List<ClaimRemindRecord> doRemind(Long taskId, boolean manual, Long operatorId, String operatorName) {
        CodeGenTask task = getOrThrow(taskId);
        // 关闭条件：认领完成 / 终止 → 自动停止
        if (task.getClaimStatus() == ClaimStatus.CLAIMED || task.getClaimStatus() == ClaimStatus.TERMINATED) {
            return List.of();
        }
        User leader = resolveLeader(task);
        Long leaderId = leader == null ? task.getLeaderId() : leader.getId();
        String leaderName = leader == null ? null : leader.getName();
        long waitDays = task.getApproveWaitingSince() == null ? 0L
                : Duration.between(task.getApproveWaitingSince(), Instant.now()).toDays();

        List<String> channels = claimConfig.channelList();
        if (channels.isEmpty()) {
            channels = List.of("IN_APP");
        }
        int round = manual ? nextManualRound(taskId) : autoRoundFor(task);

        ClaimNotifier.ClaimRemindContext ctx = new ClaimNotifier.ClaimRemindContext(
                task.getId(), task.getRequirementId(), task.getRepoId(), task.getMrUrl(),
                waitDays, round, leaderId, leaderName, claimConfig.isCcAdmin());

        List<ClaimRemindRecord> sent = new ArrayList<>();
        for (String channel : channels) {
            String dedupKey = manual
                    ? "task:" + taskId + MANUAL_MARK + round + ":channel:" + channel
                    : "task:" + taskId + ":round:" + round + ":channel:" + channel;
            if (dispatch(channel, leaderId, ctx, round, dedupKey)) {
                claimRemindRecordRepository.findByDedupKey(dedupKey).ifPresent(sent::add);
            }
            // 抄送管理员 / 需求管理员
            if (claimConfig.isCcAdmin()) {
                for (User admin : adminUsers()) {
                    String ccKey = dedupKey + ":cc:" + admin.getId();
                    dispatch(channel, admin.getId(), ctx, round, ccKey);
                }
            }
        }
        // 更新认领记录的轮次 / 最近催办时间（自动轮次）
        if (!manual) {
            CodeClaimRecord record = codeClaimRecordRepository.findByCodeGenTaskId(taskId).orElse(null);
            if (record != null) {
                record.setRemindRound(round);
                record.setLastRemindAt(Instant.now());
                codeClaimRecordRepository.save(record);
            }
        }
        auditLogService.log(task.getRequirementId(), operatorId, operatorName, "CLAIM_REMIND",
                null, ClaimStatus.WAIT_APPROVE.name(),
                Map.of("taskId", taskId, "round", round, "manual", manual,
                        "channels", String.join(",", channels)));
        return sent;
    }

    /** 单渠道幂等发送：SETNX 原子抢锁 + DB 唯一约束兜底 + 发送 + 落记录。 */
    private boolean dispatch(String channel, Long targetUserId, ClaimNotifier.ClaimRemindContext ctx,
                             int round, String dedupKey) {
        String redisKey = REDIS_PREFIX + dedupKey;
        // ① 原子抢锁（SETNX）：仅抢到锁者才实际发送，杜绝并发下重复发送（P2-3）。
        if (!cacheService.putIfAbsent(redisKey, "1", Duration.ofHours(48))) {
            return false;
        }
        // ② DB 二次去重（唯一键兜底，覆盖缓存失效/多实例缓存不共享等场景）。
        if (claimRemindRecordRepository.existsByDedupKey(dedupKey)) {
            return false;
        }
        boolean success;
        try {
            success = claimNotifier.send(channel, targetUserId, ctx);
        } catch (Exception e) {
            success = false;
            log.warn("催办发送失败 taskId={} channel={}：{}", ctx.codeGenTaskId(), channel, e.getMessage());
        }
        ClaimRemindRecord record = new ClaimRemindRecord();
        record.setId(idGenerator.nextId());
        record.setCodeGenTaskId(ctx.codeGenTaskId());
        record.setRemindRound(round);
        record.setChannel(channel);
        record.setTargetUserId(targetUserId);
        record.setSuccess(success);
        record.setDedupKey(dedupKey);
        record.setSentAt(Instant.now());
        try {
            // saveAndFlush：立即触发唯一约束校验，使并发冲突在此处即可感知/捕获，
            // 而非延迟到事务提交才抛（原 save() 不 flush 导致 catch 大概率失效，P2-3）。
            claimRemindRecordRepository.saveAndFlush(record);
        } catch (DataIntegrityViolationException e) {
            // 并发下唯一约束冲突 → 视为已由其他实例发送（幂等）
            log.debug("催办去重键冲突，跳过：{}", dedupKey);
            return false;
        }
        return true;
    }

    /**
     * 自动催办轮次（<b>按时间窗口确定性计算</b>，保证同窗口内重复调度幂等，§19.3）。
     *
     * <p>{@code round = 1 + floor((waited - threshold) / interval)}：等待越久轮次越大，
     * 但同一时间窗口内多次调度得到相同轮次 → 去重键稳定 → 不重复发送（多实例安全）。</p>
     */
    private int autoRoundFor(CodeGenTask task) {
        if (task.getApproveWaitingSince() == null) {
            return 1;
        }
        long waited = Duration.between(task.getApproveWaitingSince(), Instant.now()).toMillis();
        long threshold = claimConfig.remindThresholdMs();
        long interval = Math.max(1L, claimConfig.remindIntervalMs());
        if (waited < threshold) {
            return 1;
        }
        return 1 + (int) ((waited - threshold) / interval);
    }

    private int nextManualRound(Long taskId) {
        long existing = claimRemindRecordRepository.findByCodeGenTaskId(taskId).stream()
                .filter(r -> r.getDedupKey() != null && r.getDedupKey().contains(MANUAL_MARK))
                .count();
        return (int) existing + 1;
    }

    private List<User> adminUsers() {
        List<User> admins = new ArrayList<>();
        admins.addAll(userRepository.findByRole("PLATFORM_ADMIN"));
        admins.addAll(userRepository.findByRole("REQ_MANAGER"));
        return admins;
    }

    private User resolveLeader(CodeGenTask task) {
        if (task.getLeaderId() != null) {
            User u = userRepository.findById(task.getLeaderId()).orElse(null);
            if (u != null) {
                return u;
            }
        }
        try {
            RepoLeaderService.LeaderResolution r =
                    repoLeaderService.resolve(task.getRepoId(), task.getRequirementId());
            return userRepository.findById(r.leaderId()).orElse(null);
        } catch (IdentityUnresolvedException e) {
            return null;
        }
    }

    private CodeGenTask getOrThrow(Long taskId) {
        return codeGenTaskRepository.findById(taskId)
                .orElseThrow(() -> BusinessException.notFound("代码生成任务不存在: " + taskId));
    }
}
