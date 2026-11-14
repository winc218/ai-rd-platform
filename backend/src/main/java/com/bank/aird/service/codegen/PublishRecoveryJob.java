package com.bank.aird.service.codegen;

import com.bank.aird.common.JsonUtil;
import com.bank.aird.config.PublishRecoveryConfig;
import com.bank.aird.dto.codegen.CodeGenOutboxVO;
import com.bank.aird.dto.codegen.CommitVerifyVO;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodegenPublishOutbox;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.OutboxState;
import com.bank.aird.enums.OutboxStep;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.GitLabSyncService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 发布恢复任务：<b>先回查，再决定</b>。绝不「超时就重投」。
 *
 * <p>这个类要解决的是同一个问题的三种形态。提交是 HTTP 调用，我们只能知道「发出去了」，
 * 不能凭异常判断「对方没做」——超时、连接被重置、进程被杀，界面上都长成「失败」，
 * 而仓库那边可能已经接受了那次提交。此时三种现场必须分开处理：</p>
 *
 * <ol>
 *   <li>{@code SENDING} 停住（提交结果未知）：<b>回查分支上的真实内容</b>，与 outbox 里记的
 *       内容哈希逐项比对。全对→认领为 {@code COMMITTED}（<b>不重投</b>）；一个都不在→
 *       退回 {@code FAILED_RETRYABLE}；有文件但内容不对→{@code FAILED_TERMINAL} 交人工。</li>
 *   <li>{@code COMMITTED} 但 step 停在 {@code COMMITTED}/{@code MR_PENDING}（代码进仓了，MR 没建）：
 *       <b>只补建 MR，绝不动代码</b>。补建前必须先查该分支上是否已有 open MR——
 *       建 MR 不幂等，上次其实建成了只是没等到响应时，不查再建就会长出第二条评审线。</li>
 *   <li>{@code MR_CREATED}：<b>什么都不做</b>。区分「做完了」只能看 step，不能看 state——
 *       走完全程的行 state 仍然是 {@code COMMITTED}，把这类行当成「MR 还没建」就会往仓库里灌重复 MR。</li>
 * </ol>
 *
 * <p><b>为什么认领必须落审计</b>：认领是「把一次结果未知的提交判定为成功」，它改变的不只是自己这张表，
 * 还可能是用户对「代码到底进没进仓」的判断。没有留痕，事后就无法回答「谁把它改成已推送的、
 * 依据是什么」。所以无论定时扫到还是用户点按钮，认领动作都写一条审计，带上回查到的 sha 与比对结论。</p>
 *
 * <p><b>开关</b>：{@code app.codegen.publish-recovery.enabled}（默认 true）。它会在后台改状态，
 * 所以必须能在不改代码的前提下关掉；测试里默认关闭，由用例自己决定什么时候扫一次。</p>
 */
@Component
public class PublishRecoveryJob {

    private static final Logger log = LoggerFactory.getLogger(PublishRecoveryJob.class);

    /** 回查一致、认领成功。审计 action。 */
    static final String AUDIT_VERIFIED = "CODEGEN_COMMIT_VERIFIED";
    /** 回查发现分支内容与预期不符（需人工核对）。审计 action。 */
    static final String AUDIT_MISMATCH = "CODEGEN_COMMIT_MISMATCH";
    /** 补建 MR 成功。审计 action。 */
    static final String AUDIT_MR_RECOVERED = "CODEGEN_MR_RECOVERED";

    private static final String SYSTEM_OPERATOR = "SYSTEM";

    private final PublishOutboxService publishOutboxService;
    private final GitLabSyncService gitLabSyncService;
    private final MergeRequestComposer mergeRequestComposer;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final RequirementRepository requirementRepository;
    private final RepoRepository repoRepository;
    private final AuditLogService auditLogService;
    private final PublishRecoveryConfig config;

    private final ObjectMapper mapper = new ObjectMapper();

    public PublishRecoveryJob(PublishOutboxService publishOutboxService,
                              GitLabSyncService gitLabSyncService,
                              MergeRequestComposer mergeRequestComposer,
                              CodeGenTaskRepository codeGenTaskRepository,
                              RequirementRepository requirementRepository,
                              RepoRepository repoRepository,
                              AuditLogService auditLogService,
                              PublishRecoveryConfig config) {
        this.publishOutboxService = publishOutboxService;
        this.gitLabSyncService = gitLabSyncService;
        this.mergeRequestComposer = mergeRequestComposer;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.requirementRepository = requirementRepository;
        this.repoRepository = repoRepository;
        this.auditLogService = auditLogService;
        this.config = config;
    }

    /**
     * 定时入口（对齐 {@code MrApprovalPoller} 的 {@code @Scheduled} 范式）。
     *
     * <p><b>开关只挡定时这一条路</b>：它拦的是「后台自动改状态」，不是「用户点按钮核对」。
     * 用户点核对是他主动要求的，关掉开关不该让按钮失效；反过来，测试里关掉定时任务时，
     * 用例仍然可以自己调 {@link #recover()} 扫一次。</p>
     *
     * <p><b>整体 try/catch，绝不上抛</b>：抛在扫描循环中间会丢掉「后面那些行还没处理」的信息。
     * 这里两段各自独立 try，一段出问题不影响另一段，也不会让整个任务停摆。</p>
     */
    @Scheduled(initialDelayString = "${app.codegen.publish-recovery.initial-delay-ms:120000}",
            fixedDelayString = "#{@publishRecoveryConfig.intervalMs()}")
    public void scheduledRecover() {
        if (!config.isEnabled()) {
            return;
        }
        recover();
    }

    /** 扫一轮：先查「提交结果未知」的行，再查「代码进仓但 MR 缺」的行。 */
    public void recover() {
        try {
            recoverCommits();
        } catch (Exception e) {
            log.error("[publish-recovery] 提交结果回查异常", e);
        }
        try {
            recoverMergeRequests();
        } catch (Exception e) {
            log.error("[publish-recovery] MR 补建异常", e);
        }
    }

    // ---------- 一、提交结果未知 → 回查认领 ----------

    private void recoverCommits() {
        Instant now = Instant.now();
        Instant before = now.minusSeconds(Math.max(1, config.getStaleSeconds()));
        // 传 now 进去：FAILED_RETRYABLE 的退避到期判定要靠它。少传一个参数就得在仓储层
        // 再写一遍「此刻是几点」，而两处时间基准不同会让同一次扫描前后矛盾。
        List<CodegenPublishOutbox> stale = publishOutboxService.findStale(before, now);
        if (stale.isEmpty()) {
            return;
        }
        log.info("[publish-recovery] 发现 {} 条超时的提交中记录（阈值 {}s）", stale.size(),
                config.getStaleSeconds());
        for (CodegenPublishOutbox row : stale) {
            try {
                // 乐观锁：多实例同时扫到同一行时只有一次认领成功，另一条影响 0 行。
                if (!publishOutboxService.claimForRecovery(row.getId(), row.getAttempt(), before)) {
                    continue;
                }
                CodegenPublishOutbox claimed = publishOutboxService.requireById(row.getId());
                Verdict verdict = verify(claimed);
                applyVerdict(claimed, verdict, null, SYSTEM_OPERATOR);
            } catch (Exception e) {
                // 回查本身失败（网络、鉴权、5xx）：绝不因此判失败——「查不了」不能伪装成
                // 「查过了，不匹配」。这一行保持原状，下一轮再试。
                log.error("[publish-recovery] 回查失败，本轮跳过 outbox={} task={}",
                        row.getId(), row.getCodeGenTaskId(), e);
            }
        }
    }

    /**
     * 手动核对（{@code POST /code-gen/tasks/{id}/verify-commit}）。
     *
     * <p>用户点按钮时不受「超时阈值」限制——他就是在说「我知道这次提交可疑，帮我查」。
     * 但结论必须和定时路径<b>走同一段判定逻辑</b>：两条路径各写一份比对，迟早会分叉。</p>
     *
     * @param operatorId   操作人（可为 null，表示系统/未记录）
     * @param operatorName 操作人名称（落审计）
     */
    public RecoveryOutcome verifyAndClaim(Long taskId, Long operatorId, String operatorName) {
        // 判定逻辑只有一份（verifyAndReport），这里只丢掉「这次查没查」那个给界面看的字段。
        // 两条入口各写一遍短路判断，迟早会分叉成两套结论。
        CommitVerifyVO vo = verifyAndReport(taskId, operatorId, operatorName);
        return RecoveryOutcome.valueOf(vo.outcome());
    }

    /**
     * 与 {@link #verifyAndClaim} 同一条判定路径，但回执里带「这一次到底查没查」。
     *
     * <p><b>为什么需要这个区别</b>：成功路径上 {@code verifyAndClaim} 会短路——outbox 一旦
     * {@code COMMITTED} 就直接回 {@code CLAIMED}，{@code verify()} 一行都不跑。短路本身是对的
     * （见方法体注释），但回执只说 {@code CLAIMED}，看响应的人会以为「平台刚核过分支内容」，
     * 实际只证明「这条提交早就被认领过」。要发现这件事，此前只能去翻审计表看有没有
     * {@code CODEGEN_COMMIT_VERIFIED}——不能要求每个用户都那么做。</p>
     *
     * <p>所以这里把 {@code verifiedNow} 摊到回执上：
     * <b>短路为 false，真跑过比对为 true</b>。想知道分支此刻的现状，走只读的
     * {@link #inspect(Long)}。</p>
     */
    public CommitVerifyVO verifyAndReport(Long taskId, Long operatorId, String operatorName) {
        CodegenPublishOutbox outbox = publishOutboxService
                .findByTaskId(taskId)
                .orElse(null);
        if (outbox == null) {
            return new CommitVerifyVO(RecoveryOutcome.NOT_APPLICABLE.name(),
                    RecoveryOutcome.NOT_APPLICABLE.getLabel(), false);
        }
        if (outbox.getState() == OutboxState.COMMITTED && outbox.getCommitSha() != null) {
            // 已经认领过了：重复点按钮应当幂等成功，而不是报错或再写一条「刚刚认领」的假审计。
            // 但这里没有查过任何东西，所以 verifiedNow=false——说 true 就是替一次没发生的核对背书。
            return new CommitVerifyVO(RecoveryOutcome.CLAIMED.name(),
                    RecoveryOutcome.CLAIMED.getLabel(), false);
        }
        if (!outbox.getState().isRecoverable()) {
            return new CommitVerifyVO(RecoveryOutcome.NOT_APPLICABLE.name(),
                    RecoveryOutcome.NOT_APPLICABLE.getLabel(), false);
        }
        // 与定时路径共享同一个乐观锁（attempt 比较），只是<b>不共享时间闸门</b>：
        // 用户点按钮就是在说「现在查」，不该被后台的退避窗口挡住。
        if (!publishOutboxService.claimForManualCheck(outbox.getId(), outbox.getAttempt())) {
            CodegenPublishOutbox latest = publishOutboxService.requireById(outbox.getId());
            boolean claimed = latest.getState() == OutboxState.COMMITTED
                    && latest.getCommitSha() != null;
            RecoveryOutcome outcome = claimed
                    ? RecoveryOutcome.CLAIMED : RecoveryOutcome.NOT_APPLICABLE;
            // 抢锁失败也是「这一次没查」。
            return new CommitVerifyVO(outcome.name(), outcome.getLabel(), false);
        }
        CodegenPublishOutbox claimed = publishOutboxService.requireById(outbox.getId());
        Verdict verdict = verify(claimed);
        applyVerdict(claimed, verdict, operatorId,
                operatorName == null || operatorName.isBlank() ? SYSTEM_OPERATOR : operatorName);
        return new CommitVerifyVO(verdict.outcome().name(), verdict.outcome().getLabel(), true);
    }

    /**
     * 只读比对：把 outbox 的期望文件集与分支<b>此刻</b>的实际内容摊开来。
     *
     * <p><b>它不判定，也不改任何东西。</b>不写 outbox、不写任务行、不写审计、不发提交。
     * 分支内容与期望不一致时如实返回 {@code MISMATCH}，但那个词只表示
     * 「此刻分支上不是那一批」——⑤ 成功之后开发人员本就会继续往这条分支 push，
     * 那时不一致是<b>正常</b>的，把它做成一次判定就会误伤正常任务
     * （这也是 {@code verifyAndClaim} 保留短路的同一个理由）。</p>
     *
     * @return 没有发布记录时返回 {@code null}（不造空记录）
     */
    public CodeGenOutboxVO inspect(Long taskId) {
        return publishOutboxService.findByTaskId(taskId)
                .map(this::inspectRow)
                .orElse(null);
    }

    /**
     * 只读比对（直接给行）。语义同 {@link #inspect(Long)}。
     *
     * <p>与 {@code verify(claimed)} 用的是同一套取数动作（{@code parseExpected} → {@code getBranch}
     * → 逐文件 {@code getFileContent} → 同 {@code OutboxFile.sha256} 比哈希），
     * 但<b>只读不写</b>：{@code verify} 之后会 {@code applyVerdict} 改状态，这里一个字节都不改。</p>
     */
    public CodeGenOutboxVO inspectRow(CodegenPublishOutbox outbox) {
        if (outbox == null) {
            return null;
        }
        List<ExpectedFile> expected = parseExpected(outbox.getExpectedFileSet());
        List<PublishOutboxService.OutboxFile> expectedFiles = expected.stream()
                .map(f -> new PublishOutboxService.OutboxFile(f.path(), f.sha256(), f.action()))
                .toList();

        boolean branchExists = false;
        List<String> actual = new java.util.ArrayList<>();
        if (!expectedFiles.isEmpty()) {
            GitLabApiClient.BranchInfo branch =
                    gitLabSyncService.getBranch(outbox.getRepoId(), outbox.getBranchName());
            branchExists = branch != null && branch.exists();
            if (branchExists) {
                for (PublishOutboxService.OutboxFile f : expectedFiles) {
                    actual.add(gitLabSyncService.getFileContent(outbox.getRepoId(),
                            outbox.getBranchName(), f.path()));
                }
            }
        }
        return CodeGenOutboxVO.of(outbox.getCodeGenTaskId(),
                outbox.getState() == null ? null : outbox.getState().name(),
                outbox.getStep() == null ? null : outbox.getStep().name(),
                outbox.getRepoId(), outbox.getBranchName(), outbox.getCommitSha(),
                expectedFiles, actual, branchExists);
    }


    /**
     * 回查：拿分支当前的 HEAD，逐个文件取真实内容算哈希，与 outbox 里记的逐项比对。
     *
     * <p><b>为什么不比对 commit 元数据</b>：{@code changedFiles} 只有路径，{@code diff} 不是完整文件
     * （大文件会截断、二进制根本走不通）。唯一能回答「分支上这个状态是不是我要提交的那一次」的，
     * 只有<b>文件内容的哈希</b>。</p>
     *
     * <p>任一文件读取抛错会向上冒（由调用方跳过本行）：读不到 ≠ 不存在。</p>
     */
    private Verdict verify(CodegenPublishOutbox outbox) {
        List<ExpectedFile> expected = parseExpected(outbox.getExpectedFileSet());
        if (expected.isEmpty()) {
            // outbox 里没有可比对的期望内容：既认领不了，也不能凭空判失败。
            return new Verdict(RecoveryOutcome.NOT_APPLICABLE, null, Map.of(
                    "conclusion", "NO_EXPECTED_FILES"), 0, 0, 0);
        }
        GitLabApiClient.BranchInfo branch =
                gitLabSyncService.getBranch(outbox.getRepoId(), outbox.getBranchName());
        if (!branch.exists()) {
            return new Verdict(RecoveryOutcome.BRANCH_EMPTY, null, Map.of(
                    "conclusion", "BRANCH_MISSING"), 0, 0, expected.size());
        }
        int matched = 0;
        int presentButDifferent = 0;
        int missing = 0;
        for (ExpectedFile f : expected) {
            String actual = gitLabSyncService.getFileContent(outbox.getRepoId(),
                    outbox.getBranchName(), f.path());
            if (actual == null) {
                missing++;
                continue;
            }
            if (PublishOutboxService.OutboxFile.sha256(actual).equalsIgnoreCase(f.sha256())) {
                matched++;
            } else {
                presentButDifferent++;
            }
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("matched", matched);
        detail.put("different", presentButDifferent);
        detail.put("missing", missing);
        detail.put("expected", expected.size());
        if (matched == expected.size()) {
            return new Verdict(RecoveryOutcome.CLAIMED, branch.commitSha(), detail, matched,
                    presentButDifferent, missing);
        }
        if (matched == 0 && presentButDifferent == 0) {
            // 一个都没落地：那次提交确实没成功。但恢复任务自己<b>不重投</b>——
            // 重投等于替用户决定「再提交一次」，应由人工触发的重试来做。
            return new Verdict(RecoveryOutcome.BRANCH_EMPTY, null, detail, matched,
                    presentButDifferent, missing);
        }
        return new Verdict(RecoveryOutcome.MISMATCH, null, detail, matched,
                presentButDifferent, missing);
    }

    /** 按判定结果落库 + 留痕（定时路径与手动路径共用，避免两条路径分叉）。 */
    private void applyVerdict(CodegenPublishOutbox outbox, Verdict verdict, Long operatorId,
                              String operatorName) {
        Map<String, Object> detail = new LinkedHashMap<>(verdict.detail());
        detail.put("branch", outbox.getBranchName());
        detail.put("repoId", String.valueOf(outbox.getRepoId()));
        if (verdict.sha() != null) {
            detail.put("sha", verdict.sha());
        }
        switch (verdict.outcome()) {
            case CLAIMED -> {
                // markCommitted 要求有 sha：认领时记的必须是<b>回查到的那一次</b>，不能凭空造。
                // 它同时把任务从 COMMIT_UNCONFIRMED 推到 PUSHED（同一事务），所以下面不再
                // 单独改任务——同一次状态变化写两遍，两份实现迟早会不一致。
                publishOutboxService.markCommitted(outbox.getId(), verdict.sha());
                detail.put("conclusion", "MATCHED");
                audit(outbox, operatorId, operatorName, AUDIT_VERIFIED,
                        CodeGenStatus.COMMIT_UNCONFIRMED.name(), CodeGenStatus.PUSHED.name(), detail);
                log.info("[publish-recovery] 认领成功 task={} branch={} sha={}",
                        outbox.getCodeGenTaskId(), outbox.getBranchName(), verdict.sha());
            }
            case MISMATCH -> {
                publishOutboxService.markFailed(outbox.getId(), OutboxState.FAILED_TERMINAL,
                        "分支上的文件内容与预期不符，需人工核对（匹配 " + verdict.matched()
                                + "，内容不同 " + verdict.presentButDifferent()
                                + "，缺失 " + verdict.missing()
                                + "）：自动重投会把别人的改动冲掉");
                markTaskFailedIfNotPast(outbox, "分支内容与预期不符");
                detail.put("conclusion", "MISMATCH");
                audit(outbox, operatorId, operatorName, AUDIT_MISMATCH,
                        CodeGenStatus.COMMIT_UNCONFIRMED.name(), CodeGenStatus.FAILED.name(), detail);
                log.warn("[publish-recovery] 内容不符，终止待人工 task={} branch={}",
                        outbox.getCodeGenTaskId(), outbox.getBranchName());
            }
            case BRANCH_EMPTY -> {
                // 【为什么是 markNotLanded 而不是 markFailed(FAILED_RETRYABLE)】两者状态相同，
                // 差别在 next_retry_at：markFailed 会说「等退避到期再来查一次」，可这里我们已经
                // 查清楚了——分支上一个预期文件都没有。再排一次自动回查，它会查出同一个空分支，
                // 然后排下一次，永远循环，attempt 一直涨，审计表被同一句「未落地」刷满，
                // 而它<b>一次都不会真的去重投</b>（重投是写操作，平台不替用户决定）。
                // 所以：状态留可重试（人能点重试），但不排自动回查（没人需要再看一遍）。
                publishOutboxService.markNotLanded(outbox.getId(),
                        "分支上没有本次提交的任何内容，提交未落地；可在确认后重新发起（平台不自动重投）");
                markTaskFailedIfNotPast(outbox, "提交未落地");
                detail.put("conclusion", "BRANCH_EMPTY");
                audit(outbox, operatorId, operatorName, AUDIT_MISMATCH,
                        CodeGenStatus.COMMIT_UNCONFIRMED.name(), CodeGenStatus.FAILED.name(), detail);
                log.info("[publish-recovery] 提交未落地，退回可重试（等人工） task={} branch={}",
                        outbox.getCodeGenTaskId(), outbox.getBranchName());
            }
            default -> log.debug("[publish-recovery] 无需处理 outbox={} 判定={}",
                    outbox.getId(), verdict.outcome());
        }
    }

    /**
     * 核对出「没落地 / 对不上」时把任务从「提交待核对」落到失败态。
     *
     * <p><b>为什么必须落</b>：{@code COMMIT_UNCONFIRMED} 的语义是「我还没查清」。查完了却
     * 让任务继续停在那个状态，页面会一直提示用户「点核对提交」——而他刚点过，
     * 结论就写在下面。状态是给人看的，不是给流程看的：查清了就得说清。</p>
     *
     * <p><b>为什么不能无条件写</b>：已经越过 {@code PUSHED} 的任务（{@code MR_CREATED} /
     * {@code REVIEWING} / {@code CLAIMED} / {@code TERMINATED}）不该被一个迟到的核对结论
     * 拽回失败——那只可能是并发下的旧读数。</p>
     */
    private void markTaskFailedIfNotPast(CodegenPublishOutbox outbox, String reason) {
        CodeGenTask task = codeGenTaskRepository.findById(outbox.getCodeGenTaskId()).orElse(null);
        if (task == null) {
            log.warn("[publish-recovery] 核对后找不到任务 outbox={} task={}",
                    outbox.getId(), outbox.getCodeGenTaskId());
            return;
        }
        CodeGenStatus current = task.getStatus();
        if (current == CodeGenStatus.MR_CREATED || current == CodeGenStatus.REVIEWING
                || current == CodeGenStatus.CLAIMED || current == CodeGenStatus.TERMINATED) {
            log.warn("[publish-recovery] 任务已推进到 {}，不被迟到结论拽回：{} task={}",
                    current, reason, task.getId());
            return;
        }
        task.setStatus(CodeGenStatus.FAILED);
        task.setUpdatedAt(Instant.now());
        codeGenTaskRepository.save(task);
    }

    // ---------- 二、代码进仓但 MR 缺 → 只补 MR ----------

    private void recoverMergeRequests() {
        Instant before = Instant.now().minusSeconds(Math.max(1, config.getMrStaleSeconds()));
        List<CodegenPublishOutbox> pending = publishOutboxService.findMrPendingStale(before);
        if (pending.isEmpty()) {
            return;
        }
        log.info("[publish-recovery] 发现 {} 条『代码已进仓、MR 未建』的记录（阈值 {}s）",
                pending.size(), config.getMrStaleSeconds());
        for (CodegenPublishOutbox row : pending) {
            try {
                if (!publishOutboxService.claimMrRecovery(row.getId(), row.getAttempt())) {
                    continue;
                }
                backfillMergeRequest(publishOutboxService.requireById(row.getId()));
            } catch (Exception e) {
                // 补建失败保持原 step，下一轮再试；绝不因为「MR 建不出来」去重投代码。
                log.error("[publish-recovery] 补建 MR 失败，下一轮再试 outbox={} task={}",
                        row.getId(), row.getCodeGenTaskId(), e);
            }
        }
    }

    private void backfillMergeRequest(CodegenPublishOutbox outbox) {
        CodeGenTask task = codeGenTaskRepository.findById(outbox.getCodeGenTaskId()).orElse(null);
        if (task == null) {
            log.warn("[publish-recovery] 补建 MR 时找不到任务 outbox={} task={}",
                    outbox.getId(), outbox.getCodeGenTaskId());
            return;
        }
        Repo repo = repoRepository.findById(task.getRepoId()).orElse(null);
        Requirement requirement = requirementRepository.findById(outbox.getRequirementId()).orElse(null);
        if (repo == null || requirement == null) {
            log.warn("[publish-recovery] 补建 MR 缺仓库或需求 outbox={} repo={} req={}",
                    outbox.getId(), task.getRepoId(), outbox.getRequirementId());
            return;
        }
        // 【必须先查】建 MR 不幂等：上次其实建成了、只是没等到响应时，不查就建会造出第二个 MR，
        // 同一需求长出两条评审线，认领的人不知道哪条算数。
        GitLabApiClient.MrInfo existing =
                gitLabSyncService.findOpenMrByBranch(repo.getId(), outbox.getBranchName());
        String iid;
        String url;
        String source;
        if (existing != null && existing.exists() && existing.iid() != null) {
            iid = existing.iid();
            url = existing.webUrl();
            source = "EXISTING";
            log.info("[publish-recovery] 分支上已有 open MR，认领而不新建 repo={} branch={} iid={}",
                    repo.getRepoKey(), outbox.getBranchName(), iid);
        } else {
            String title = mergeRequestComposer.title(requirement, repo);
            String desc = mergeRequestComposer.description(requirement,
                    task.getConflictReportJson(), task.getXrepoGroupId());
            GitLabApiClient.MrInfo created = gitLabSyncService.createMergeRequest(repo.getId(),
                    outbox.getBranchName(), null, title, desc);
            if (created == null || !created.exists() || created.iid() == null) {
                log.warn("[publish-recovery] 上游未返回 MR id，保持待建 outbox={}", outbox.getId());
                return;
            }
            iid = created.iid();
            url = created.webUrl();
            source = "CREATED";
        }
        publishOutboxService.markMrCreated(outbox.getId(), iid, url);

        task.setMrIid(iid);
        task.setMrUrl(url);
        // 恢复路径只推进到 MR_CREATED：进入 REVIEWING 需要认领卡点（ClaimGate）的上下文，
        // 那是正常链路的有序步骤，不由后台补建顺手完成。
        if (task.getStatus() != CodeGenStatus.REVIEWING && task.getStatus() != CodeGenStatus.CLAIMED) {
            task.setStatus(CodeGenStatus.MR_CREATED);
        }
        task.setUpdatedAt(Instant.now());
        codeGenTaskRepository.save(task);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("repoId", String.valueOf(repo.getId()));
        detail.put("branch", outbox.getBranchName());
        detail.put("mrIid", iid);
        detail.put("source", source);
        detail.put("commitSha", outbox.getCommitSha());
        audit(outbox, null, SYSTEM_OPERATOR, AUDIT_MR_RECOVERED, CodeGenStatus.PUSHED.name(),
                CodeGenStatus.MR_CREATED.name(), detail);
        log.info("[publish-recovery] MR 补建完成 task={} iid={} source={}",
                task.getId(), iid, source);
    }

    // ---------- 辅助 ----------

    private void audit(CodegenPublishOutbox outbox, Long operatorId, String operatorName,
                       String action, String stageFrom, String stageTo, Map<String, Object> detail) {
        auditLogService.logRequiresNew(outbox.getRequirementId(), operatorId, operatorName, action,
                stageFrom, stageTo, detail);
    }

    /**
     * outbox 里记的一个期望文件。
     *
     * @param action 当时打算做的动作（create / update / delete）。比对本身不看它——
     *               判定「这批内容是不是我的」只靠路径与内容哈希；但只读端要把原始意图
     *               一并摊给用户看，否则他无法判断「这条该不该出现在分支上」。
     */
    private record ExpectedFile(String path, String sha256, String action) {
    }

    private record Verdict(RecoveryOutcome outcome, String sha, Map<String, Object> detail,
                           int matched, int presentButDifferent, int missing) {
    }

    private List<ExpectedFile> parseExpected(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode array = mapper.readTree(json);
            if (!array.isArray()) {
                return List.of();
            }
            List<ExpectedFile> files = new java.util.ArrayList<>();
            for (JsonNode node : array) {
                String path = node.path("path").asText(null);
                String sha = node.path("contentSha256").asText(null);
                String action = node.path("action").asText(null);
                if (path != null && !path.isBlank() && sha != null && !sha.isBlank()) {
                    files.add(new ExpectedFile(path, sha, action));
                }
            }
            return files;
        } catch (Exception e) {
            log.error("[publish-recovery] 期望文件集解析失败，按无法比对处理：{}",
                    JsonUtil.toJson(Map.of("error", String.valueOf(e.getMessage()))));
            return List.of();
        }
    }

    /** 「核对提交」的结论。 */
    public enum RecoveryOutcome {
        /** 分支上的内容与预期逐项一致，已认领为 COMMITTED。 */
        CLAIMED("已核对并认领"),
        /** 分支上有同名文件但内容不符：需人工核对，不重投。 */
        MISMATCH("内容不符，需人工核对"),
        /** 分支上没有本次提交的任何内容：退回可重试，但不自动重投。 */
        BRANCH_EMPTY("提交未落地，可人工重试"),
        /** 该任务没有可核对的发布记录，或当前状态不允许核对。 */
        NOT_APPLICABLE("无可核对记录");

        private final String label;

        RecoveryOutcome(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }
}
