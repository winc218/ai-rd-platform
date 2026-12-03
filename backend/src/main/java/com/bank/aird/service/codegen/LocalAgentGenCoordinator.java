package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.entity.CodegenPublishOutbox;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.OutboxState;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.StageConfirmService;
import com.bank.aird.service.StateMachineService;
import com.bank.aird.service.claim.CodeGenClaimService;
import com.bank.aird.service.identity.IdentityUnresolvedException;
import com.bank.aird.service.identity.RepoLeaderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模式B 本地 Agent 生成协调器（对齐 07 §3 / §4.4）。
 *
 * <p>全链路：阻断（{@code CODE_GEN_LOCAL_BLOCKED}）→ 登记分支（{@code WAIT_REGISTER}）→
 * 手动确认（{@code WAIT_MANUAL_CONFIRM}）→ 回查（{@code VERIFYING}）→ 通过放行（{@code VERIFIED}，
 * 写 {@code CodeGenVerifyRecord} + {@code StageApproval}） / 失败退回（{@code BLOCKED_VERIFY_FAILED}）。</p>
 *
 * <p><b>核心约束（决策1）</b>：模式B <b>唯一放行依据 = {@code gitlabVerified=true}</b>；
 * 用户点击"确认完成"<b>仅推进到 VERIFYING，绝不放行</b>。</p>
 */
@Service
public class LocalAgentGenCoordinator {

    private static final Logger log = LoggerFactory.getLogger(LocalAgentGenCoordinator.class);

    /**
     * {@code code_gen_task.verify_reason} 的列宽（V36）。
     *
     * <p><b>写入端必须自己截断</b>：本仓已经因为列宽出过一次 500
     * （{@code audit_log.stage_to} 塞进 37 字符的白名单串），同样的坑不踩第二遍——
     * 一条长原因不该把「保存结论」这个动作打挂。</p>
     */
    static final int VERIFY_REASON_MAX = 1000;

    private final RequirementRepository requirementRepository;
    private final ReqRepoLinkRepository reqRepoLinkRepository;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final CodeGenVerifyRecordRepository verifyRecordRepository;
    private final UserRepository userRepository;
    private final GitLabSyncService gitLabSyncService;
    private final CodeGenModeResolver modeResolver;
    private final StageConfirmService stageConfirmService;
    private final CodeGenClaimService codeGenClaimService;
    private final RepoLeaderService repoLeaderService;
    private final AuditLogService auditLogService;
    private final IdGenerator idGenerator;
    /** 重试门禁要查发布失败分类：{@code FAILED_TERMINAL} 不许从人工入口绕过去重跑一遍。 */
    private final PublishOutboxService publishOutboxService;

    /**
     * 回查时的<b>内容对账</b>（P3）：证明「你推的就是平台给你的那份」，而不只是「有差异」。
     *
     * <p>没有落库产物的任务（V42 之前）返回 {@code applied=false}，此时保持原判定——
     * 「没素材」不能变成「判失败」。</p>
     */
    private final GeneratedContentVerifier contentVerifier;

    @Value("${app.codegen.reject-rollback-node:AUTO_BY_DEFECT}")
    private String rejectRollbackNode;

    public LocalAgentGenCoordinator(RequirementRepository requirementRepository,
                                    ReqRepoLinkRepository reqRepoLinkRepository,
                                    CodeGenTaskRepository codeGenTaskRepository,
                                    CodeGenVerifyRecordRepository verifyRecordRepository,
                                    UserRepository userRepository,
                                    GitLabSyncService gitLabSyncService,
                                    CodeGenModeResolver modeResolver,
                                    StageConfirmService stageConfirmService,
                                    CodeGenClaimService codeGenClaimService,
                                    RepoLeaderService repoLeaderService,
                                    AuditLogService auditLogService,
                                    IdGenerator idGenerator,
                                    PublishOutboxService publishOutboxService,
                                    GeneratedContentVerifier contentVerifier) {
        this.requirementRepository = requirementRepository;
        this.reqRepoLinkRepository = reqRepoLinkRepository;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.verifyRecordRepository = verifyRecordRepository;
        this.userRepository = userRepository;
        this.gitLabSyncService = gitLabSyncService;
        this.modeResolver = modeResolver;
        this.stageConfirmService = stageConfirmService;
        this.codeGenClaimService = codeGenClaimService;
        this.repoLeaderService = repoLeaderService;
        this.auditLogService = auditLogService;
        this.idGenerator = idGenerator;
        this.publishOutboxService = publishOutboxService;
        this.contentVerifier = contentVerifier;
    }

    // ---------- 启动（阻断） ----------

    /** 模式B 启动：主流程阻断，生成待办，等待登记分支。 */
    @Transactional
    public List<CodeGenTask> start(Long requirementId, List<Long> repoIds, Long operatorId, String operatorName) {
        return start(requirementId, repoIds, operatorId, operatorName, false);
    }

    /** 同 {@link #start(Long, List, Long, String)}，但可显式跳过 ⑤ 的前置状态门禁。 */
    @Transactional
    public List<CodeGenTask> start(Long requirementId, List<Long> repoIds, Long operatorId, String operatorName,
                                   boolean forceStageGate) {
        Requirement requirement = requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        List<Long> targets = resolveRepoIds(requirementId, repoIds);
        if (targets.isEmpty()) {
            throw BusinessException.conflict("请先确认本需求涉及仓库（ReqRepoLink 为空，无法发起本地 Agent 生成）");
        }
        CodeGenMode mode = modeResolver.resolve(CodeGenMode.LOCAL);
        // 默认卡死：不合法的来源状态抛 409，不再静默放行
        StateMachineService.StageEntry stageEntry =
                modeResolver.enterCodeGenStage(requirement, operatorId, operatorName, forceStageGate);

        List<CodeGenTask> tasks = new ArrayList<>();
        for (Long repoId : targets) {
            CodeGenTask task = new CodeGenTask();
            task.setId(idGenerator.nextId());
            task.setRequirementId(requirement.getId());
            task.setPlanId(requirement.getPlanId());
            task.setMode(mode);
            task.setRepoId(repoId);
            task.setBranchName("feature/" + requirement.getCode());
            task.setStatus(CodeGenStatus.BLOCKED);
            task.setGitlabVerified(false);
            task.setRetryRound(0);
            // 产物归属（V52）：与模式A 同口径，谁发起归谁
            task.setOwnerId(operatorId);
            task.setOwnerName(operatorName);
            // 「本次跳过了 ④ 确认」落到任务行上，与模式A 保持一致
            if (stageEntry.bypassed()) {
                task.setStageGateBypassed(Boolean.TRUE);
                task.setStageGateBypassFrom(stageEntry.from() == null ? null : stageEntry.from().name());
            }
            // 尽力解析登记牵头人（T09：author 一致性校验的比对对象；解析不到则留空由回查时再试）
            task.setLeaderId(resolveLeaderIdQuietly(repoId, requirement.getId()));
            // 【V37】记下基线（默认分支 + 它此刻的 HEAD）：回查要判的是「相对基线有没有交付」，
            // 不是「这个 commit 改了几个文件」。取不到不让任务创建失败（resolveBaseline 内部兜住，
            // 返回 sha=null，回查走退化路径并在 reason 里写明）。
            GitLabSyncService.Baseline baseline = gitLabSyncService.resolveBaseline(repoId, operatorId);
            task.setBaseRef(baseline.ref());
            task.setBaseSha(baseline.sha());
            task.setCreatedAt(Instant.now());
            task.setUpdatedAt(Instant.now());
            tasks.add(codeGenTaskRepository.save(task));
            auditLogService.log(requirement.getId(), operatorId, operatorName, "CODEGEN_LOCAL_BLOCKED",
                    null, CodeGenStatus.BLOCKED.name(),
                    Map.of("repoId", repoId, "suggestedBranch", task.getBranchName()));
        }
        return tasks;
    }

    // ---------- 登记分支 ----------

    /**
     * 登记分支（对齐 07 §3.1 / §9.5 接口 34）。
     *
     * <ul>
     *   <li><b>携带分支名</b>：{@code BLOCKED}/{@code WAIT_REGISTER}/{@code BLOCKED_VERIFY_FAILED} → {@code WAIT_MANUAL_CONFIRM}，
     *       记录分支名并声明"本地已 push"。</li>
     *   <li><b>不携带分支名</b>：视为「进入登记环节」，{@code BLOCKED}/{@code BLOCKED_VERIFY_FAILED} → {@code WAIT_REGISTER}
     *       （对齐 §3.1 状态图 {@code BLOCKED --> WAIT_REGISTER} 与 {@code BLOCKED_VERIFY_FAILED --> WAIT_REGISTER}）。</li>
     * </ul>
     *
     * <p><b>接受 {@code BLOCKED_VERIFY_FAILED} 作为合法前置态</b>：回查失败后用户可<b>重新登记分支</b>
     * （修正分支/重新 push），不放行。</p>
     */
    @Transactional
    public CodeGenTask registerBranch(Long taskId, String branchName, Long operatorId, String operatorName) {
        CodeGenTask task = getOrThrow(taskId);
        if (branchName == null || branchName.isBlank()) {
            // 未携带分支名 = 进入「登记分支」环节（BLOCKED/BLOCKED_VERIFY_FAILED → WAIT_REGISTER）
            return enterRegister(task, operatorId, operatorName);
        }
        if (task.getStatus() != CodeGenStatus.BLOCKED
                && task.getStatus() != CodeGenStatus.WAIT_REGISTER
                && task.getStatus() != CodeGenStatus.BLOCKED_VERIFY_FAILED) {
            throw BusinessException.conflict("当前任务状态为「" + task.getStatus().getLabel() + "」，不可登记分支");
        }
        task.setBranchName(branchName.trim());
        task.setRegisteredBy(operatorName);
        task.setRegisteredAt(Instant.now());
        task.setStatus(CodeGenStatus.WAIT_MANUAL_CONFIRM);
        task.setUpdatedAt(Instant.now());
        CodeGenTask saved = codeGenTaskRepository.save(task);
        auditLogService.log(task.getRequirementId(), operatorId, operatorName, "CODEGEN_LOCAL_REGISTER_BRANCH",
                CodeGenStatus.BLOCKED.name(), CodeGenStatus.WAIT_MANUAL_CONFIRM.name(),
                Map.of("branch", branchName));
        return saved;
    }

    /** 进入「登记分支」环节（{@code BLOCKED}/{@code BLOCKED_VERIFY_FAILED}/{@code WAIT_REGISTER} → {@code WAIT_REGISTER}）。 */
    @Transactional
    public CodeGenTask enterRegister(Long taskId, Long operatorId, String operatorName) {
        return enterRegister(getOrThrow(taskId), operatorId, operatorName);
    }

    private CodeGenTask enterRegister(CodeGenTask task, Long operatorId, String operatorName) {
        if (task.getStatus() != CodeGenStatus.BLOCKED
                && task.getStatus() != CodeGenStatus.BLOCKED_VERIFY_FAILED
                && task.getStatus() != CodeGenStatus.WAIT_REGISTER) {
            throw BusinessException.conflict("当前任务状态为「" + task.getStatus().getLabel() + "」，不可进入登记环节");
        }
        String from = task.getStatus().name();
        task.setStatus(CodeGenStatus.WAIT_REGISTER);
        task.setUpdatedAt(Instant.now());
        CodeGenTask saved = codeGenTaskRepository.save(task);
        auditLogService.log(task.getRequirementId(), operatorId, operatorName, "CODEGEN_LOCAL_ENTER_REGISTER",
                from, CodeGenStatus.WAIT_REGISTER.name(), Map.of("taskId", task.getId()));
        return saved;
    }

    // ---------- 手动确认（仅推进到 VERIFYING，绝不放行） ----------

    /**
     * 用户点击「确认完成」→ 校验 {@code branchName} 与登记值一致后，仅声明推进到 {@code VERIFYING} 并触发回查，
     * <b>不作放行依据</b>。
     *
     * @param branchName 前端声明（须与 {@link #registerBranch} 登记的 {@code task.branchName} 一致，否则拒绝）
     */
    @Transactional
    public CodeGenTask confirmLocal(Long taskId, String branchName, Long operatorId, String operatorName) {
        CodeGenTask task = getOrThrow(taskId);
        if (task.getStatus() != CodeGenStatus.WAIT_MANUAL_CONFIRM) {
            throw BusinessException.conflict("当前任务状态为「" + task.getStatus().getLabel()
                    + "」，需先登记分支（WAIT_MANUAL_CONFIRM）后再确认");
        }
        // 校验：提交的 branchName 必须与已登记分支一致（对齐 07 §9.5 接口 35）
        if (branchName == null || branchName.isBlank()) {
            throw new BusinessException(400, "branchName 不能为空");
        }
        String registered = task.getBranchName();
        if (registered == null || !registered.trim().equals(branchName.trim())) {
            throw BusinessException.conflict("提交的 branchName「" + branchName.trim()
                    + "」与已登记分支「" + registered + "」不一致，请重走分支登记（register-branch）");
        }
        task.setStatus(CodeGenStatus.VERIFYING);
        task.setUpdatedAt(Instant.now());
        codeGenTaskRepository.save(task);
        auditLogService.log(task.getRequirementId(), operatorId, operatorName, "CODEGEN_LOCAL_CONFIRM",
                CodeGenStatus.WAIT_MANUAL_CONFIRM.name(), CodeGenStatus.VERIFYING.name(),
                "用户声明已 push，触发平台回查（不作放行依据）");
        // 手动确认后立即回查（放行唯一依据 = 回查通过）
        verifyInternal(task, operatorId, operatorName);
        return codeGenTaskRepository.findById(taskId).orElse(task);
    }

    // ---------- 回查（放行依据） ----------

    /** 手动触发回查（接口 36）。 */
    @Transactional
    public GitLabSyncService.VerifyResult verify(Long taskId, Long operatorId, String operatorName) {
        CodeGenTask task = getOrThrow(taskId);
        return verifyInternal(task, operatorId, operatorName);
    }

    private GitLabSyncService.VerifyResult verifyInternal(CodeGenTask task, Long operatorId, String operatorName) {
        // 传操作人：读私有仓库要用他自己的个人 Git 凭据（与「代码索引」同一套），
        // 不传就退化成匿名请求 → 私有库 404 → 被误报成「分支不存在」。
        GitLabSyncService.VerifyResult result;
        try {
            result = gitLabSyncService.verifyBranchAndCommit(
                    task.getRepoId(), task.getBranchName(), task.getCommitSha(), task.getLeaderId(),
                    operatorId, task.getBaseSha(), task.getBaseRef());
        } catch (RuntimeException e) {
            // 【V36 纪律】**没查成 ≠ 查了不通过**。上游 500 / 凭据服务炸了这类情况下没有结论：
            // 任务状态不动、verifyReason 也不动（保持上一次的值），只记一条日志。
            // 若在这里写一句"回查失败"，开发会照着它去改一个可能根本没问题的分支。
            log.warn("回查未取得结论（taskId={}，分支={}）：{}。本次不改任务状态与 verifyReason（保持上一次的值）",
                    task.getId(), task.getBranchName(), e.getMessage());
            throw e;
        }

        // 【T09 + P1-1 fail-closed】在「分支存在 + commit 存在 + 非空 diff」基础上追加 author 一致性校验
        // （防冒名，对齐 07 §20.1）：author.name/email 须与登记牵头人一致，不一致则回查不通过（不得放行）。
        // 严格判定：仅当 identityMatched 明确为 TRUE 才视为通过；null（牵头人未解析/无 git 邮箱等无法校验）
        // 一律 fail-closed 阻断，绝不静默放行。
        boolean identityOk = Boolean.TRUE.equals(result.identityMatched());
        boolean finalPassed = result.passed() && identityOk;
        String effectiveReason;
        if (!result.passed()) {
            // 服务层已经把「分支不存在 / commit 不存在 / 变更数未知 / 无差异」说全了，原样透传。
            // **不要在这里再包一层**——包了就会出现「回查失败：分支不存在：…」这种叠字。
            effectiveReason = result.reason();
        } else if (!identityOk) {
            if (result.identityMatched() == null) {
                // 无法完成校验（牵头人未解析 / 用户不存在 / 未配 gitEmail）→ fail-closed。
                // identityMismatchReason 已是「无法完成 author 一致性校验：<具体缺失>」，
                // 所以这里只补「后果」，不再重复「一致性校验」这四个字（同一句里说两遍读着别扭）。
                effectiveReason = nvl(result.identityMismatchReason())
                        + "（fail-closed，回查失败）";
            } else {
                // 【V36 修正】**「实际 / 应为」只在一处成形**：服务层给的 identityMismatchReason
                // 已经是「实际：<作者邮箱>，应为：<牵头人邮箱>」。这里若再自己拼一遍
                // 「（实际：name / email，应为：<整段>）」，现场原文就变成
                // 「…不一致（实际：a / a@x.com，应为：实际：a@x.com，应为：b@abc-bank.com）…」
                // ——两个「实际/应为」，而且第一个「应为」后面跟的不是邮箱。读的人只会更迷糊。
                effectiveReason = "提交作者与登记牵头人不一致："
                        + nvl(result.identityMismatchReason()) + "，回查失败";
            }
        } else {
            effectiveReason = result.reason();
        }

        // ================= 内容对账（P3）=================
        // 「有差异」不等于「是这份」。逐文件比 sha256，三类结论分开报：
        // 被改动（要他把改动退回去或说明）与缺失（要他补推）是两条不同的路。
        // 读取失败会抛（上层按「没取得结论」处理），绝不落成 mismatched——
        // 把「查不了」写成「你改坏了」，会让人去改一份本来没问题的代码。
        // 变更清单直接取回查那一次 compare 的结果：**不新增外部调用**（两次 compare 之间上游可能变，
        // 会得出两份自相矛盾的结论）。无基线时它是 null，差额只能判 UNKNOWN。
        GeneratedContentVerifier.ContentCheck contentCheck = contentVerifier.verify(
                task.getId(), task.getRepoId(), verifiedShaOf(task, result), operatorId,
                result.changedFiles(), result.changedFilesComplete(), result.comparedWithBase());
        // 【P7】差额永不参与放行：下面只把它**追加成一句话**，一个字都不改 finalPassed 的判定。
        String unmatchedSentence = GeneratedContentVerifier.unmatchedReason(contentCheck.unmatched());
        if (contentCheck.failed()) {
            finalPassed = false;
            // 内容不一致是最直接的原因，放最前面；若身份也没过，接在后面，别把两条线索丢一条
            effectiveReason = GeneratedContentVerifier.failureReason(contentCheck)
                    + (identityOk ? "" : "；同时：" + nvl(effectiveReason))
                    // AC2：已经失败了也要把差额列出来——两条线都要留，
                    // 不许因为"反正不通过"就把"平台没看哪些文件"这件事吞掉
                    + (unmatchedSentence == null ? "" : "；" + unmatchedSentence);
            log.warn("回查内容对账不通过：taskId={} mismatched={} missing={}",
                    task.getId(), contentCheck.mismatched(), contentCheck.missing());
        } else if (contentCheck.applied()) {
            effectiveReason = nvl(effectiveReason) + "；" + GeneratedContentVerifier.passReason(contentCheck);
        }

        CodeGenVerifyRecord record = new CodeGenVerifyRecord();
        record.setId(idGenerator.nextId());
        record.setCodeGenTaskId(task.getId());
        record.setRepoId(task.getRepoId());
        record.setBranchName(task.getBranchName());
        record.setBranchExists(result.branchExists());
        record.setHeadCommit(result.headCommit());
        record.setCommitExists(result.commitExists());
        record.setDiffSummary(result.diffSummary());
        // V39：把变更文件数单独落成整数列，供证据等级判 E2（不许解析 diffSummary 的中文）
        record.setChangedFileCount(result.changedFileCount());
        record.setPassed(finalPassed);
        record.setOperator(operatorName);
        record.setVerifyTime(Instant.now());
        record.setAuthorName(result.authorName());
        record.setAuthorEmail(result.authorEmail());
        record.setCommitterName(result.committerName());
        record.setCommitterEmail(result.committerEmail());
        record.setIdentityMatched(result.identityMatched());
        record.setIdentityMismatchReason(result.identityMismatchReason());
        // V43：差额单独成列（塞进 verify_reason 会被 VARCHAR(1000) 截成半句）
        record.setUnmatchedState(contentCheck.unmatched().state().name());
        record.setUnmatchedFiles(joinUnmatched(contentCheck.unmatched()));
        verifyRecordRepository.save(record);

        task.setLastVerifyAt(Instant.now());
        // 【D4 核实结论】模式B（手工登记分支）从不写 commit_sha，而
        // TestReportIngestService.latestPlatformCommit() 正是读这一列——于是模式B 的需求上传报告时
        // 永远拿不到 platformCommit，报告的 ownership 只能是 SELF_DECLARED，E3/E4 对它们<b>永久不可达</b>。
        // 这不是等级算法的问题，是数据源缺一环。处置：回查通过时把「本次实际被验的 sha」补写进去
        // （只在列为空时写，见 decideCommitSha 的三条分支）。
        CommitShaDecision shaDecision = finalPassed
                ? decideCommitSha(task.getCommitSha(), verifiedShaOf(task, result))
                : CommitShaDecision.NONE;
        Map<String, Object> detail = verifyDetail(result);
        if (shaDecision.note() != null) {
            detail.put("commitShaBackfill", shaDecision.note());
        }
        // 内容对账的三类明细进快照：界面要显示「几个被改动、几个缺失、分别是哪些」
        detail.put("contentCheckApplied", contentCheck.applied());
        detail.put("contentMatched", contentCheck.matched());
        detail.put("contentMismatched", contentCheck.mismatched());
        detail.put("contentMissing", contentCheck.missing());
        // 二进制未比对：单独一档，别让它看起来像"已一致"（平台根本不保存它的内容）
        detail.put("contentBinarySkipped", contentCheck.binarySkipped());
        // 差额四态进快照：界面要显示"不在对账范围 N 个"，且 UNKNOWN 不许渲染成 0 个
        detail.put("unmatchedState", contentCheck.unmatched().state().name());
        detail.put("unmatchedCount", contentCheck.unmatched().paths().size());
        detail.put("unmatchedFiles", contentCheck.unmatched().paths());
        task.setVerifyDetailJson(JsonUtil.toJson(detail));
        // 【V36】无论通过还是失败都落结论：通过时也有信息量（例如「变更文件数 6」）。
        // 与 lastVerifyAt 用同一时刻，避免「原因」与「时间」对不上。
        recordVerifyConclusion(task, effectiveReason, task.getLastVerifyAt());
        if (finalPassed) {
            task.setGitlabVerified(true);
            task.setStatus(CodeGenStatus.VERIFIED);
            task.setUpdatedAt(Instant.now());
            if (shaDecision.write() != null) {
                task.setCommitSha(shaDecision.write());
                log.info("回查通过：任务 {} 原未记录提交，补写本次被验的 sha={}（报告归属从此可用）",
                        task.getId(), shaDecision.write());
            } else if (shaDecision.note() != null) {
                // 已有值且与本次验到的不一致：**不覆盖**。覆盖会让此前基于旧值归属的报告凭空失效，
                // 那是改历史。留痕让人能看出来「登记的和验到的不是一个」。
                log.warn("回查通过但任务 {} 的提交不一致，未覆盖：{}", task.getId(), shaDecision.note());
            }
            codeGenTaskRepository.save(task);
            // 放行：复用既有卡点机制（StageApproval 留痕），需求状态仍停留 ⑤ 代码生成评审中
            User operator = requireUser(operatorId);
            stageConfirmService.confirmLocalCodeGen(task.getRequirementId(), task.getId(), operator,
                    "GitLab 回查通过：" + effectiveReason);
            // 回查通过后建/关联 MR → 进入认领卡点（卡点⑥，阶段⑤尾段；§18.2 / §4.4）
            ensureMergeRequest(task);
            codeGenClaimService.enterClaimGate(task.getId());
            auditLogService.log(task.getRequirementId(), operatorId, operatorName, "CODEGEN_LOCAL_VERIFIED",
                    CodeGenStatus.VERIFYING.name(), CodeGenStatus.VERIFIED.name(),
                    Map.of("branch", String.valueOf(task.getBranchName()), "reason", effectiveReason));
        } else {
            task.setGitlabVerified(false);
            task.setStatus(CodeGenStatus.BLOCKED_VERIFY_FAILED);
            task.setUpdatedAt(Instant.now());
            codeGenTaskRepository.save(task);
            auditLogService.log(task.getRequirementId(), operatorId, operatorName, "CODEGEN_LOCAL_VERIFY_FAILED",
                    CodeGenStatus.VERIFYING.name(), CodeGenStatus.BLOCKED_VERIFY_FAILED.name(),
                    Map.of("branch", String.valueOf(task.getBranchName()), "reason", effectiveReason,
                            "identityMatched", String.valueOf(result.identityMatched())));
        }
        return result;
    }

    /**
     * 把回查结论写进任务行（V36）——<b>通过和失败都写</b>，供界面展示「实际 vs 应为」这类信息。
     *
     * <p>调用点只有 {@code verifyInternal} 一处（回查拿到结论之后）。<b>没拿到结论时不要调</b>：
     * 「没查成」不是「查了不通过」，写错这一笔会让开发去改一个本来没问题的分支。</p>
     *
     * <p>包级可见（{@code package-private}）是故意的：截断逻辑必须能被直接测到
     * （一条 &gt;1000 字符的结论在真实回查链路里很难造出来，但列宽风险是真实的）。</p>
     *
     * @param task   任务（调用方负责保存）
     * @param reason 结论原文（可为 null）
     * @param at     结论时间（与 {@code lastVerifyAt} 同一时刻）
     */
    void recordVerifyConclusion(CodeGenTask task, String reason, Instant at) {
        task.setVerifyReason(truncateVerifyReason(reason, VERIFY_REASON_MAX));
        task.setVerifyAt(at);
    }

    /**
     * 回写 {@code commit_sha} 的决策结果。
     *
     * @param write 要写的 sha；{@code null} 表示<b>不写</b>
     * @param note  不改写时的说明（用于 {@code verify_detail_json} 与日志）；{@code null} 表示无需说明
     */
    record CommitShaDecision(String write, String note) {

        /** 不写、也不用解释（本次没有可写的 sha，或列里已经是同一个值）。 */
        static final CommitShaDecision NONE = new CommitShaDecision(null, null);
    }

    /**
     * 决定要不要把「本次实际被验的 sha」回写 {@code code_gen_task.commit_sha}。
     *
     * <p><b>三条分支，一条都不许合并</b>：</p>
     * <ol>
     *   <li>列为空 → 写。这正是模式B 缺的那一环：不写这一列，
     *       {@code latestPlatformCommit()} 永远为空，报告只能自证，E3/E4 永久不可达。</li>
     *   <li>列里已是同一个 sha → 不写（无事发生，不必留说明）。</li>
     *   <li>列里是别的 sha → <b>绝不覆盖</b>，只留说明。覆盖会让此前基于旧值归属的报告凭空失效——
     *       那是改历史，而历史恰恰是证据链最不能动的东西。留说明则让人看得出「登记的和验到的不是一个」。</li>
     * </ol>
     *
     * <p>包级可见（{@code package-private}）是故意的：三条分支都要能被直接测到，
     * 而第 3 条在真实链路里几乎构造不出来（有值时回查就按那个值验，不会验到别的 sha）。</p>
     *
     * @param current  任务行上现有的 {@code commit_sha}（可空）
     * @param verified 本次实际被读取并判定过的 sha（可空）
     * @return 决策（永不为 null）
     */
    static CommitShaDecision decideCommitSha(String current, String verified) {
        if (verified == null || verified.isBlank()) {
            // 没读到任何 sha → 什么都不写。写一个猜的 sha 比留空坏得多。
            return CommitShaDecision.NONE;
        }
        String v = verified.trim();
        if (current == null || current.isBlank()) {
            return new CommitShaDecision(v, null);
        }
        if (current.trim().equalsIgnoreCase(v)) {
            return CommitShaDecision.NONE;
        }
        return new CommitShaDecision(null,
                "任务登记 sha=" + shortSha(current) + "，本次验到 " + shortSha(v) + "，未覆盖");
    }

    /**
     * 本次回查<b>实际验的</b> sha。
     *
     * <p>与 {@code GitLabSyncService.verifyBranchAndCommit} 的取舍逐字一致：登记了 commit 就验登记的那个，
     * 没登记才验分支 HEAD。所以这里不许自己再判断一次「哪个更像」——两处判断迟早会分叉。</p>
     *
     * @param task   任务
     * @param result 回查结果
     * @return 实际被验的 sha（可能为空）
     */
    private static String verifiedShaOf(CodeGenTask task, GitLabSyncService.VerifyResult result) {
        String expect = task.getCommitSha();
        if (expect != null && !expect.isBlank()) {
            return expect;
        }
        return result == null ? null : result.headCommit();
    }

    /** sha 前 7 位（说明用；空返回「空」而不是 "null"）。 */
    private static String shortSha(String sha) {
        if (sha == null || sha.isBlank()) {
            return "空";
        }
        String s = sha.trim();
        return s.length() <= 7 ? s : s.substring(0, 7);
    }

    /**
     * 按列宽截断回查结论（超长则截断并补一个「…」）。
     *
     * <p>为什么按 Java {@code length()} 而不是码点数：代理对（emoji 等）在 Java 里算 2，在库里算 1，
     * 按前者截断只会更短、不会超列宽——安全方向。</p>
     *
     * @param reason 原始结论（可为 null）
     * @param max    列宽（{@code > 0}）
     * @return 不超过 {@code max} 个字符的结论；null 入参返回 null
     */
    static String truncateVerifyReason(String reason, int max) {
        if (reason == null) {
            return null;
        }
        String trimmed = reason.trim();
        if (trimmed.length() <= max) {
            return trimmed;
        }
        // 截到 max-1 再补「…」，保证总长度恰好不超过 max（不靠数据库报错来提醒我们）
        String cut = trimmed.substring(0, Math.max(0, max - 1)) + "…";
        log.warn("回查结论超过 {} 字符已截断（原长 {}），请检查原因生成侧是否拼进了不该拼的内容：{}",
                max, trimmed.length(), cut);
        return cut;
    }

    /** 模式B 回查通过后建/关联 MR（无 MR 时创建；mock 下返回模拟 MR）。 */
    private void ensureMergeRequest(CodeGenTask task) {
        if (task.getMrIid() != null && !task.getMrIid().isBlank()) {
            return;
        }
        try {
            String title = "[REQ-" + task.getRequirementId() + "] 本地 Agent 生成 @" + task.getRepoId();
            String desc = "## 模式B 本地 Agent 生成\n分支：" + task.getBranchName()
                    + "\n回查通过（分支/commit/diff + author 一致性）。\n";
            GitLabApiClient.MrInfo mr = gitLabSyncService.createMergeRequest(
                    task.getRepoId(), task.getBranchName(), null, title, desc);
            task.setMrIid(mr.iid());
            task.setMrUrl(mr.webUrl());
            task.setUpdatedAt(Instant.now());
            codeGenTaskRepository.save(task);
        } catch (Exception e) {
            // 建 MR 失败不阻断放行（认领卡点仍可通过手动刷新推进）
            auditLogService.log(task.getRequirementId(), null, "SYSTEM", "CODEGEN_LOCAL_MR_CREATE_FAILED",
                    null, null, Map.of("taskId", task.getId(), "error", String.valueOf(e.getMessage())));
        }
    }

    /** 尽力解析仓库牵头人（解析不到返回 null，不阻断）。 */
    private Long resolveLeaderIdQuietly(Long repoId, Long requirementId) {
        try {
            RepoLeaderService.LeaderResolution r = repoLeaderService.resolve(repoId, requirementId);
            return r.leaderId();
        } catch (IdentityUnresolvedException e) {
            return null;
        }
    }

    private String nvl(String s) {
        return s == null ? "" : s;
    }

    // ---------- 重试 / 终止 ----------

    /**
     * 重试：模式B 重回登记（WAIT_REGISTER）；模式A 重置轮次。
     *
     * <p><b>门禁</b>：发布失败分类为 {@code FAILED_TERMINAL}（401/403/400/404/409）的任务
     * <b>拒绝重试</b>。理由不是保守，是诚实：{@code PlatformGenCoordinator#classifyPublishFailure}
     * 已经判定「重试一百次也还是同一个结果」，自动侧据此永不重排（{@code markFailed} 只给
     * {@code FAILED_RETRYABLE} 算 {@code next_retry_at}）。人工入口此前不带这个判断，
     * 于是同一个注定失败的发布，用户点一次「重试提交」就能把它复位成一条看起来还能继续走的状态，
     * 再走回同一堵 401 墙。</p>
     *
     * <p><b>更正（2026-11-21 实测）：本方法不产生任何模型调用。</b>此前这里写着「每次都要付一次
     * 模型调用」，那句话是错的。本方法只改任务行的 {@code status} 与 {@code retryRound}，没有任何
     * 一行调用生成入口：{@code generateArtifacts} 的调用点与定义都在 {@code PlatformGenCoordinator}，
     * 而它的唯一入口是 {@code POST /code-gen/tasks} 的 {@code run}（每次新建任务，
     * 且 {@code runOne} 会把 {@code retryRound} 重置为 0）。两种模式各自落点如下：</p>
     * <ul>
     *   <li><b>模式B</b> 置 {@code WAIT_REGISTER}：这是一个用户可继续操作的真实状态
     *       （{@code registry} 从它出发，走到 {@code WAIT_MANUAL_CONFIRM} → {@code VERIFYING}），
     *       所以模式B 的「重试」是有效的。</li>
     *   <li><b>模式A</b> 置 {@code MODE_SELECTED} 并把 {@code retryRound}+1：两者都无人读取——
     *       后端全仓没有任何一处读 {@code MODE_SELECTED}，{@code CodeGenStatus.GENERATING}
     *       在全后端没有任何赋值点，三个 {@code @Scheduled} 只按 {@code claimStatus} 或 outbox
     *       状态扫描；{@code retryRound} 的唯一读点在 {@code generateArtifacts}，而那条路只从
     *       {@code runOne} 进、每笔新任务都从 0 开始。<b>也就是说模式A 的「重试」今天停在这一步，
     *       不会自己往下走，也不花钱。</b>这是另一笔账（重试对模式A 实际无效），未在本笔修。</li>
     * </ul>
     *
     * <p>没有 outbox 行（任务从未走到发布环节）不属于任何一种失败分类，今天仍放行；
     * 「判断不了」该算哪一档是产品口径，未定之前不在这里静默收紧。</p>
     */
    @Transactional
    public CodeGenTask retry(Long taskId, Long operatorId, String operatorName) {
        CodeGenTask task = getOrThrow(taskId);
        OutboxState outboxState = publishOutboxService.findByTaskId(taskId)
                .map(CodegenPublishOutbox::getState)
                .orElse(null);
        if (outboxState == OutboxState.FAILED_TERMINAL) {
            // 先判后改：断言写在「状态有没有变」上，实现必须先拒绝、再谈别的。
            throw BusinessException.conflict(
                    "该任务的发布失败属于终态（凭据或内容冲突，重试同一个操作不会改变结果），"
                            + "不能重试。请先修正原因（例如更新仓库凭据或解决冲突）后再重新发起代码生成。");
        }
        if (task.getMode() == CodeGenMode.LOCAL) {
            task.setStatus(CodeGenStatus.WAIT_REGISTER);
            task.setGitlabVerified(false);
        } else {
            task.setRetryRound((task.getRetryRound() == null ? 0 : task.getRetryRound()) + 1);
            task.setStatus(CodeGenStatus.MODE_SELECTED);
        }
        task.setUpdatedAt(Instant.now());
        CodeGenTask saved = codeGenTaskRepository.save(task);
        auditLogService.log(task.getRequirementId(), operatorId, operatorName, "CODEGEN_RETRY",
                null, saved.getStatus().name(), Map.of("taskId", taskId));
        return saved;
    }

    /** 终止。 */
    @Transactional
    public CodeGenTask terminate(Long taskId, String reason, Long operatorId, String operatorName) {
        CodeGenTask task = getOrThrow(taskId);
        task.setStatus(CodeGenStatus.TERMINATED);
        task.setUpdatedAt(Instant.now());
        CodeGenTask saved = codeGenTaskRepository.save(task);
        auditLogService.log(task.getRequirementId(), operatorId, operatorName, "CODEGEN_TERMINATE",
                null, CodeGenStatus.TERMINATED.name(), Map.of("reason", reason == null ? "" : reason));
        return saved;
    }

    /** 回查记录（倒序）。 */
    public List<CodeGenVerifyRecord> verifyRecords(Long taskId) {
        getOrThrow(taskId);
        return verifyRecordRepository.findByCodeGenTaskIdOrderByVerifyTimeDesc(taskId);
    }

    // ---------- 内部 ----------

    public CodeGenTask getOrThrow(Long taskId) {
        return codeGenTaskRepository.findById(taskId)
                .orElseThrow(() -> BusinessException.notFound("代码生成任务不存在: " + taskId));
    }

    private User requireUser(Long operatorId) {
        return userRepository.findById(operatorId)
                .orElseThrow(() -> BusinessException.notFound("操作人不存在: " + operatorId));
    }

    private List<Long> resolveRepoIds(Long requirementId, List<Long> repoIds) {
        if (repoIds != null && !repoIds.isEmpty()) {
            return repoIds;
        }
        List<Long> fromLinks = new ArrayList<>();
        for (ReqRepoLink link : reqRepoLinkRepository.findByRequirementId(requirementId)) {
            fromLinks.add(link.getRepoId());
        }
        return fromLinks;
    }

    /** 差额路径落库的文本上限（与 diffSummary 同风格；超了截断并写"等 N 个"）。 */
    private static final int UNMATCHED_TEXT_MAX = 2000;

    /**
     * 差额路径 → 落库文本。
     *
     * <p>取值约定（与 V43 注释一致）：{@code null} = 没有清单可写（历史行 / 未知 / 不适用）；
     * {@code ""} = 查过了，确实没有包外文件。</p>
     *
     * @param unmatched 差额
     * @return 落库文本
     */
    static String joinUnmatched(GeneratedContentVerifier.UnmatchedSet unmatched) {
        if (unmatched == null || unmatched.state() == GeneratedContentVerifier.UnmatchedState.UNKNOWN
                || unmatched.state() == GeneratedContentVerifier.UnmatchedState.NOT_APPLICABLE) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        int written = 0;
        for (String path : unmatched.paths()) {
            String next = sb.length() == 0 ? path : "、" + path;
            if (sb.length() + next.length() > UNMATCHED_TEXT_MAX) {
                // 截断就要说出来：剩下的条数是一个**真数**，不是"大约"
                sb.append("…等 ").append(unmatched.paths().size()).append(" 个");
                return sb.toString();
            }
            sb.append(next);
            written++;
        }
        if (written < unmatched.paths().size()) {
            sb.append("…等 ").append(unmatched.paths().size()).append(" 个");
        }
        return sb.toString();
    }

    private Map<String, Object> verifyDetail(GitLabSyncService.VerifyResult r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("branchExists", r.branchExists());
        m.put("headCommit", r.headCommit());
        m.put("commitExists", r.commitExists());
        m.put("diffSummary", r.diffSummary());
        m.put("passed", r.passed());
        m.put("authorName", r.authorName());
        m.put("authorEmail", r.authorEmail());
        m.put("committerName", r.committerName());
        m.put("committerEmail", r.committerEmail());
        m.put("identityMatched", r.identityMatched());
        m.put("identityMismatchReason", r.identityMismatchReason());
        m.put("reason", r.reason());
        // 【V37】把「用的哪把尺子」也留痕：同一句「变更 3 个文件」在「相对基线」与「单个提交」
        // 两种口径下含义不同，事后复盘必须能区分。
        m.put("baseRef", r.baseRef());
        m.put("baseSha", r.baseSha());
        m.put("comparedWithBase", r.comparedWithBase());
        m.put("rejectRollbackNode", rejectRollbackNode);
        return m;
    }
}
