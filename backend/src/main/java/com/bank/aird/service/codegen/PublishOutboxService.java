package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.CodegenPublishOutbox;
import com.bank.aird.enums.OutboxState;
import com.bank.aird.enums.OutboxStep;
import com.bank.aird.repository.CodegenPublishOutboxRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 发布 outbox 的读写入口。
 *
 * <p><b>为什么每一步各自一个独立事务（{@code REQUIRES_NEW}）</b>：这不是为了「更细」，
 * 而是整个 outbox 存在的理由。外部 HTTP 打出去之后，进程可能在任何毫秒崩掉；
 * 只有<b>在 HTTP 之前</b>把 {@code SENDING} 真提交进库，崩溃后才知道「这一次的状态不知道」。
 * 如果这些写操作挂在调用方事务上，事务还没提交就发 HTTP，崩了就是库里什么都没有——
 * 恢复任务压根不会知道有过这次尝试，重试也就成了「第一次」。</p>
 *
 * <p>用的是 {@link TransactionTemplate} 而不是在方法上加 {@code @Transactional}：</p>
 * <ul>
 *   <li>本类方法都是<b>由外部调用</b>的，代理能生效，但 {@code REQUIRES_NEW} 需要显式声明；</li>
 *   <li>更重要的是让「事务在哪里结束」在代码里一眼可见——这正是本类要解决的问题，
 *       不该藏在一个注解里。</li>
 * </ul>
 */
@Service
public class PublishOutboxService {

    private static final Logger log = LoggerFactory.getLogger(PublishOutboxService.class);

    /** 可重试失败的默认退避：第一次 30 秒，之后按 attempt 线性放大（有上限）。 */
    private static final Duration BASE_RETRY_DELAY = Duration.ofSeconds(30);
    private static final Duration MAX_RETRY_DELAY = Duration.ofMinutes(30);

    private final CodegenPublishOutboxRepository outboxRepository;
    private final IdGenerator idGenerator;
    private final TransactionTemplate tx;

    public PublishOutboxService(CodegenPublishOutboxRepository outboxRepository,
                                IdGenerator idGenerator,
                                PlatformTransactionManager transactionManager) {
        this.outboxRepository = outboxRepository;
        this.idGenerator = idGenerator;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * 待提交文件（outbox 里的不可变快照项）。
     *
     * @param path          仓库相对路径（已过路径闸门）
     * @param contentSha256 内容哈希（小写十六进制）——判断「远端那次提交是不是我的」只能靠它
     * @param action        create / update / delete
     */
    public record OutboxFile(String path, String contentSha256, String action) {

        /**
         * 由路径与内容构造：哈希在这里算，调用方拿不到「忘了算哈希」的机会。
         */
        public static OutboxFile of(String path, String content, String action) {
            if (path == null || path.isBlank()) {
                throw new IllegalArgumentException("待提交文件的路径不能为空");
            }
            return new OutboxFile(path, sha256(content == null ? "" : content), action);
        }

        /** SHA-256 十六进制小写。 */
        static String sha256(String content) {
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                byte[] hash = digest.digest(content.getBytes(StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder(hash.length * 2);
                for (byte b : hash) {
                    sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                    sb.append(Character.forDigit(b & 0xF, 16));
                }
                return sb.toString();
            } catch (NoSuchAlgorithmException e) {
                // SHA-256 是 JDK 必备算法，走到这里说明运行环境坏了，不能降级成「不校验」
                throw new IllegalStateException("运行环境缺少 SHA-256，无法计算内容指纹", e);
            }
        }
    }

    // ---------- 事务 1：开单 ----------

    /**
     * 写 outbox 行（{@code PENDING} / {@code BRANCH_READY}）。
     *
     * <p>此刻分支还没建、文件还没提交，写下来的是一份<b>意图</b>：我打算把哪些内容
     * 提交到哪个分支。之后的每一步都以这一行为准，不再重新计算内容。</p>
     */
    public CodegenPublishOutbox open(Long taskId, Long requirementId, Long repoId,
                                     String branchName, String baseRef,
                                     List<OutboxFile> expectedFiles) {
        if (taskId == null || requirementId == null || repoId == null) {
            throw new IllegalArgumentException("outbox 开单缺少 taskId / requirementId / repoId");
        }
        if (branchName == null || branchName.isBlank()) {
            throw new IllegalArgumentException("outbox 开单缺少分支名");
        }
        if (expectedFiles == null || expectedFiles.isEmpty()) {
            // 空清单开单等于承诺一件没内容的事，后面会被当成「提交成功但零文件」
            throw new IllegalArgumentException("outbox 开单缺少待提交文件清单");
        }
        String snapshotJson = serialize(expectedFiles);
        return tx.execute(status -> {
            CodegenPublishOutbox row = new CodegenPublishOutbox();
            row.setId(idGenerator.nextId());
            row.setCodeGenTaskId(taskId);
            row.setRequirementId(requirementId);
            row.setRepoId(repoId);
            row.setBranchName(branchName);
            row.setBaseRef(baseRef);
            row.setExpectedFileSet(snapshotJson);
            row.setStep(OutboxStep.BRANCH_READY);
            row.setState(OutboxState.PENDING);
            row.setAttempt(0);
            row.setCreatedAt(Instant.now());
            row.setUpdatedAt(Instant.now());
            CodegenPublishOutbox saved = outboxRepository.save(row);
            log.info("[publish-outbox] 开单 task={} repo={} branch={} files={}",
                    taskId, repoId, branchName, expectedFiles.size());
            return saved;
        });
    }

    // ---------- 事务 2：先落地，再打网络 ----------

    /**
     * 标记「正在提交」并 {@code attempt + 1}。
     *
     * <p><b>这一步必须真提交进库之后才能调用 {@code commitFiles}</b>。它是崩溃后
     * 唯一能说明「可能已经提交了」的证据；顺序反了，这行就永远不会存在。</p>
     */
    public void markSending(Long id) {
        tx.executeWithoutResult(status -> outboxRepository.findById(id).ifPresent(row -> {
            row.setState(OutboxState.SENDING);
            row.setStep(OutboxStep.COMMITTING);
            row.setAttempt(row.getAttempt() == null ? 1 : row.getAttempt() + 1);
            row.setLastAttemptAt(Instant.now());
            row.setUpdatedAt(Instant.now());
            outboxRepository.save(row);
        }));
    }

    // ---------- 事务 3：结果落地 ----------

    /**
     * 提交成功。
     *
     * <p>sha 为空直接拒——没有 commit id 就「确认提交成功」，正是本系列要消灭的假成功。</p>
     */
    public void markCommitted(Long id, String commitSha) {
        if (commitSha == null || commitSha.isBlank()) {
            throw new IllegalArgumentException("没有 commit id 不能标记提交成功");
        }
        tx.executeWithoutResult(status -> outboxRepository.findById(id).ifPresent(row -> {
            row.setState(OutboxState.COMMITTED);
            row.setStep(OutboxStep.COMMITTED);
            row.setCommitSha(commitSha.trim());
            row.setLastError(null);
            row.setNextRetryAt(null);
            row.setUpdatedAt(Instant.now());
            outboxRepository.save(row);
        }));
    }

    /**
     * 失败落地。{@code FAILED_RETRYABLE} 会算出 {@code next_retry_at}，终态不会。
     */
    public void markFailed(Long id, OutboxState state, String error) {
        if (state == null) {
            throw new IllegalArgumentException("失败必须给出状态");
        }
        if (state == OutboxState.COMMITTED) {
            throw new IllegalArgumentException("成功态要走 markCommitted（它要求 commit id），不能从失败入口进");
        }
        if (state == OutboxState.PENDING || state == OutboxState.SENDING) {
            throw new IllegalArgumentException("失败态不能是 " + state + "——那会把「已尝试过」的信息抹掉");
        }
        tx.executeWithoutResult(status -> outboxRepository.findById(id).ifPresent(row -> {
            row.setState(state);
            row.setLastError(truncate(error));
            row.setUpdatedAt(Instant.now());
            if (state == OutboxState.FAILED_RETRYABLE) {
                int attempt = row.getAttempt() == null ? 1 : row.getAttempt();
                row.setNextRetryAt(Instant.now().plus(retryDelay(attempt)));
            } else {
                row.setNextRetryAt(null);
            }
            outboxRepository.save(row);
        }));
    }

    /**
     * MR 阶段起跑：<b>打建 MR 的 HTTP 之前</b>先把 {@code step} 推到 {@link OutboxStep#MR_PENDING}。
     *
     * <p>和 {@code markSending} 是同一个道理，也是同一个理由：建 MR 也是一次网络调用，
     * 也会超时、也会因为进程重启而中断。不发这一步就发 HTTP，崩溃后库里只剩
     * {@code COMMITTED}，恢复任务认不出「代码在仓里但 MR 没建」，于是这一行永远躺着——
     * 用户看到「已推送分支」，页面上却没有任何 review 入口。</p>
     *
     * <p>前置条件是 {@code state == COMMITTED}：代码都还没确认进仓就进 MR 阶段，
     * 只能是调用顺序错了；静默改数据会把「这次到底做到哪一步」又变成猜的。</p>
     */
    public void markMrPending(Long id) {
        tx.executeWithoutResult(status -> {
            CodegenPublishOutbox row = outboxRepository.findById(id)
                    .orElseThrow(() -> new BusinessException(404, "发布记录不存在：" + id));
            if (row.getStep() == OutboxStep.MR_CREATED) {
                throw new IllegalStateException("MR 已建，step 不能回退到 " + OutboxStep.MR_PENDING + "：" + id);
            }
            if (row.getState() != OutboxState.COMMITTED) {
                throw new IllegalStateException("提交未确认（state=" + row.getState()
                        + "）不能进入 MR 阶段：" + id);
            }
            if (row.getStep() == OutboxStep.MR_PENDING) {
                return;
            }
            row.setStep(OutboxStep.MR_PENDING);
            row.setUpdatedAt(Instant.now());
            outboxRepository.save(row);
            log.info("[publish-outbox] 进入 MR 阶段 task={} branch={}", row.getCodeGenTaskId(), row.getBranchName());
        });
    }

    /** MR 已创建：写 MR 信息并把 step 推到终点。 */
    public void markMrCreated(Long id, String mrIid, String mrUrl) {
        tx.executeWithoutResult(status -> outboxRepository.findById(id).ifPresent(row -> {
            row.setStep(OutboxStep.MR_CREATED);
            row.setMrIid(mrIid);
            row.setMrUrl(mrUrl);
            row.setUpdatedAt(Instant.now());
            outboxRepository.save(row);
        }));
    }

    // ---------- 恢复任务用 ----------

    /**
     * 取某个代码任务最近一次的发布记录。
     *
     * <p>一个任务正常只会有一行；但重试路径会重新 {@code open}，所以按创建时间取最新那一行——
     * 拿旧行去核对等于拿上一次的期望去比这一次的分支。</p>
     */
    public Optional<CodegenPublishOutbox> findByTaskId(Long taskId) {
        if (taskId == null) {
            return Optional.empty();
        }
        return outboxRepository.findFirstByCodeGenTaskIdOrderByCreatedAtDesc(taskId);
    }

    /**
     * 找出「状态存疑且超过阈值没动过」的行。
     *
     * <p>只认 {@code SENDING} / {@code UNKNOWN}：{@code PENDING} 表示还没打过网络，
     * 去回查它等于凭空猜；终态不该再被自动碰。</p>
     */
    public List<CodegenPublishOutbox> findStale(Instant before) {
        return outboxRepository.findByStateInAndUpdatedAtBefore(
                List.of(OutboxState.SENDING, OutboxState.UNKNOWN), before);
    }

    /**
     * 认领一行用于恢复。
     *
     * @param expectedAttempt 读到该行时的 {@code attempt}
     * @return true = 认领成功；false = 已被别人先认领或该行已不是可恢复状态
     */
    public boolean claimForRecovery(Long id, int expectedAttempt) {
        Integer updated = tx.execute(status ->
                outboxRepository.claimForRecovery(id, expectedAttempt, Instant.now()));
        return updated != null && updated > 0;
    }

    // ---------- 补建 MR 用（口子二） ----------

    /**
     * 找出「代码已进仓、MR 还没建、且超过阈值没动过」的行。
     *
     * <p>与 {@link #findStale} 是两个互不相交的集合：那边挑的是「提交结果未知」
     * （{@code SENDING}/{@code UNKNOWN}），这边挑的是「提交已确认、MR 阶段没走完」。
     * 一行同时只会落在一个集合里——{@code state} 只有一个值。</p>
     */
    public List<CodegenPublishOutbox> findMrPendingStale(Instant before) {
        return outboxRepository.findMrPendingStale(before);
    }

    /**
     * 认领一行用于补建 MR（乐观锁，同 {@link #claimForRecovery}）。
     *
     * <p>补建 MR 不是幂等的——上游会照着同一条请求造出第二个 MR，所以两个线程必须
     * 只有一个真的去发请求。条件更新是这里的唯一保障。</p>
     */
    public boolean claimMrRecovery(Long id, int expectedAttempt) {
        Integer updated = tx.execute(status ->
                outboxRepository.claimMrRecovery(id, expectedAttempt, Instant.now()));
        return updated != null && updated > 0;
    }

    /** 退避时长：30s × attempt，上限 30 分钟。 */
    static Duration retryDelay(int attempt) {
        long seconds = BASE_RETRY_DELAY.getSeconds() * Math.max(1, attempt);
        return seconds >= MAX_RETRY_DELAY.getSeconds() ? MAX_RETRY_DELAY : Duration.ofSeconds(seconds);
    }

    // ---------- 序列化 ----------

    /**
     * {@code expected_file_set} 的 JSON 形态：{@code [{"path":..,"contentSha256":..,"action":..}]}。
     *
     * <p>用 {@link JsonUtil} 而不是手工拼字符串：路径里可能出现引号或反斜杠，
     * 手工拼出来的 JSON 会在恢复任务比对时炸掉，而那时现场已经过去了。</p>
     */
    static String serialize(List<OutboxFile> files) {
        List<Map<String, String>> items = new ArrayList<>(files.size());
        for (OutboxFile f : files) {
            Map<String, String> item = new LinkedHashMap<>();
            item.put("path", f.path());
            item.put("contentSha256", f.contentSha256());
            item.put("action", f.action());
            items.add(item);
        }
        return JsonUtil.toJson(items);
    }

    private static String truncate(String error) {
        if (error == null) {
            return null;
        }
        return error.length() <= 4000 ? error : error.substring(0, 4000);
    }

    /** 供协调器在异常路径上读取（不额外开事务，只读）。 */
    public CodegenPublishOutbox requireById(Long id) {
        return outboxRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "发布记录不存在：" + id));
    }
}
