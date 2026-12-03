package com.bank.aird.service.codegen;

import com.bank.aird.ai.AiCallContext;
import com.bank.aird.ai.AiGateway;
import com.bank.aird.ai.AiResult;
import com.bank.aird.ai.AiRunMeta;
import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.CodeGenChangePlan;
import com.bank.aird.entity.CodeGenChangePlanItem;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodegenPublishOutbox;
import com.bank.aird.entity.CommitIdentitySnapshot;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoMemoryChunk;
import com.bank.aird.entity.RepoMemoryIndex;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.IdentityCheckResult;
import com.bank.aird.enums.IndexStatus;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.OutboxState;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.infra.CommitFileActions;
import com.bank.aird.infra.CommitPublisher;
import com.bank.aird.repository.CodeGenChangePlanItemRepository;
import com.bank.aird.repository.CodeGenChangePlanRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CommitIdentitySnapshotRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RepoMemoryChunkRepository;
import com.bank.aird.repository.RepoMemoryIndexRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.StateMachineService;
import com.bank.aird.service.claim.CodeGenClaimService;
import com.bank.aird.service.identity.GitIdentityResolver;
import com.bank.aird.service.identity.IdentityUnresolvedException;
import com.bank.aird.service.identity.ResolvedIdentity;
import com.bank.aird.service.repo.RepoContextRetriever;
import com.bank.aird.service.repo.RepoService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 模式A 平台自动生成协调器（对齐 07 §3.1 / §4.3）。
 *
 * <p>全链路：加锁 → 分配工作区 {@code {planCode}/{reqCode}} → 组装上下文（档案锁定仓库/模块 → RAG 取片段）
 * → 生成多文件 → 冲突预检 → 建分支 {@code feature/REQ-{planCode}-{seq}} → 提交 → 建 MR
 * （描述注入冲突预检 + 涉及仓库 + 关联 MR）→ {@code MR_CREATED} → {@code REVIEWING}（进入 ⑥ 代码评审）。</p>
 *
 * <p><b>与状态机衔接（T05 收尾）</b>：模式A 终态为 {@code REVIEWING}，表示「已进入⑥代码评审环节，等待牵头人在
 * GitLab approve 认领」；<b>requirement 仍停留 ⑤ {@code CODE_GEN_REVIEWING}</b>，本协调器<b>不推进</b>到 ⑦
 * {@code UNIT_TEST_VERIFYING}（认领卡点 {@code ClaimGate} 属 T08）。</p>
 *
 * <p><b>与 {@link AutoLoopOrchestrator} 的关系（待明确项）</b>：07 §3.1 写「沿用 {@code AutoLoopOrchestrator} 自闭环」，
 * 但现有 {@code AutoLoopOrchestrator.run} 的语义为「针对特性故事/用户故事，按文件级 pass/fail 自动修复重试」，
 * 与「代码评审 = 等待 GitLab 牵头人 approve 认领」不匹配；按 T05 约束<b>不做强行改造</b>，仅沿用其
 * {@code entersAutoLoop(CodeGenMode)} 的模式判定能力（仅模式A 进入自闭环），代码评审的自动流转与认领卡点留待 T08。
 * 该语义差异已作为<b>待明确项</b>上报。</p>
 */
@Service
public class PlatformGenCoordinator {

    private static final Logger log = LoggerFactory.getLogger(PlatformGenCoordinator.class);

    private final RequirementRepository requirementRepository;
    private final UserStoryRepository userStoryRepository;
    /** ⑤ 的产物来自模型（经 {@link ModelArtifactAdapter} 校验），不再是模板拼装。 */
    private final AiGateway aiGateway;
    private final ModelArtifactAdapter modelArtifactAdapter;
    private final ReqRepoLinkRepository reqRepoLinkRepository;
    private final RepoRepository repoRepository;
    private final RepoService repoService;
    private final RepoContextRetriever contextRetriever;
    private final GitLabSyncService gitLabSyncService;
    private final CodeGenConcurrencyService concurrencyService;
    private final ConflictPrecheckService conflictPrecheckService;
    /** 发布 outbox：把「打算提交什么」先落成库里的事实，再做外部调用。 */
    private final PublishOutboxService publishOutboxService;
    /** MR 标题/描述的唯一产出口（正常链路与恢复任务补建共用，文案只有一份）。 */
    private final MergeRequestComposer mergeRequestComposer;

    /** 仓库索引（只读）：提交前判断产物里的路径是否已存在于仓库，用于推断 changeType。 */
    private final RepoMemoryChunkRepository repoMemoryChunkRepository;
    /** 仓库索引记录（只读）：用于判断索引是否<b>可用</b>——空片段列表不等于索引可用。 */
    private final RepoMemoryIndexRepository repoMemoryIndexRepository;
    private final CodeGenModeResolver modeResolver;
    private final CommitMessageMetaBuilder commitMessageMetaBuilder;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final CodeGenClaimService codeGenClaimService;
    private final GitIdentityResolver gitIdentityResolver;
    private final CommitIdentitySnapshotRepository commitIdentitySnapshotRepository;

    /**
     * 「改动计划」层开关（P0-1）。<b>默认关闭</b>。
     *
     * <p>为什么默认关：它多一次人工动作。客户要"少打扰"的场景（批量/夜间生成），这个闸门就是负担。
     * 默认关 + 显式打开，比默认开再教人怎么关要诚实（PRD §11）。</p>
     *
     * <p><b>关闭时对本类的影响必须是零</b>：{@link ChangePlanScope#NONE} 一路传下去，
     * 不写计划表、不改状态、不过滤产物——{@code ChangePlanDisabledTest} 守这一条。</p>
     */
    @Value("${app.codegen.plan.enabled:false}")
    private boolean changePlanEnabled = false;

    /**
     * 平台是否<b>代开发推送代码</b>。<b>默认关闭</b>（用户 2026-12-03 决策）。
     *
     * <p>关闭时的形态：平台生成代码 → 产物落 {@code code_gen_file} → <b>到此为止</b>。
     * 不解析 Git 身份、不建分支、不提交、不建 MR。人导出补丁包（{@code POST /code-gen/tasks/{id}/patch-bundle}）
     * 在本机 apply/commit/push，再回平台「核对提交」（{@code verify} / {@code verify-commit}）。</p>
     *
     * <p><b>为什么默认关</b>：平台用自己的方式写别人的分支，代价是「同一需求两个人的产物互相覆盖」
     * 与「推送失败后状态语义含混」两件难事。不写分支，这两件根本不会发生。
     * 打开它仍是要支持既有部署（{@code CODEGEN_PLATFORM_PUSH_ENABLED=true}），不是留后门。</p>
     *
     * <p><b>短路点必须在「产物已落库」之后</b>：那一行（{@code generatedFileStore.saveForTask}）
     * 才是补丁包的全部素材来源。放在它之前，默认路径导出的包会是空的——而"平台给的"是这条路上唯一的东西。</p>
     * <p><b>默认值只在 {@code application.yml} 一处定义</b>（{@code codegen.platform-push-enabled}），
     * 这里的 {@code :false} 只是「配置项缺失」时的兜底、与该值同义。
     * ⚠️ 改默认请改 yml——变异验证时踩过：只把这里的 {@code :false} 改成 {@code :true}，
     * 因为 yml 里有显式配置项（配置项优先于注解默认），<b>行为一点没变、用例全绿</b>。
     * 同一个默认值写两处，就一定会有人在改错的那一处上「验证」通过。</p>
     */
    @Value("${app.codegen.platform-push-enabled:false}")
    private boolean platformPushEnabled = false;

    /** 改动计划（P0-1）：一个任务一份，靠 {@code (task_id)} 唯一约束兜住。 */
    private final CodeGenChangePlanRepository changePlanRepository;
    private final CodeGenChangePlanItemRepository changePlanItemRepository;
    private final AuditLogService auditLogService;
    private final IdGenerator idGenerator;
    /**
     * 被拒明细的落库与回查。协调器只用它的写半边（失败路径），
     * 读半边在 {@link com.bank.aird.controller.CodeGenController} 的只读端点上。
     */
    private final ArtifactRejectionService artifactRejectionService;

    /**
     * 生成产物落库（V42）。写入点在<b>生成成功之后、任何外部调用之前</b>——
     * 路径C（平台生成、人在本地提交）靠它拿到内容；push 之前不写，失败路径就永远没有素材。
     */
    private final GeneratedFileStore generatedFileStore;

    /**
     * 失败留痕用的独立事务（{@code REQUIRES_NEW} 语义）。
     *
     * <p>用 {@link TransactionTemplate} 而不是在私有方法上加 {@code @Transactional}：
     * {@code @Transactional} 靠代理生效，同一个类内部的自调用<b>不会</b>经过代理，
     * 加了也等于没加——那会造出「以为失败了会留痕、其实会随外层回滚」的假保障。</p>
     */
    private final TransactionTemplate failureTx;

    public PlatformGenCoordinator(RequirementRepository requirementRepository,
                                  UserStoryRepository userStoryRepository,
                                  AiGateway aiGateway,
                                  ModelArtifactAdapter modelArtifactAdapter,
                                  ReqRepoLinkRepository reqRepoLinkRepository,
                                  RepoRepository repoRepository,
                                  RepoService repoService,
                                  RepoContextRetriever contextRetriever,
                                  GitLabSyncService gitLabSyncService,
                                  CodeGenConcurrencyService concurrencyService,
                                  ConflictPrecheckService conflictPrecheckService,
                                  RepoMemoryChunkRepository repoMemoryChunkRepository,
                                  RepoMemoryIndexRepository repoMemoryIndexRepository,
                                  PublishOutboxService publishOutboxService,
                                  MergeRequestComposer mergeRequestComposer,
                                  CodeGenModeResolver modeResolver,
                                  CommitMessageMetaBuilder commitMessageMetaBuilder,
                                  CodeGenTaskRepository codeGenTaskRepository,
                                  CodeGenClaimService codeGenClaimService,
                                  GitIdentityResolver gitIdentityResolver,
                                  CommitIdentitySnapshotRepository commitIdentitySnapshotRepository,
                                  AuditLogService auditLogService,
                                  IdGenerator idGenerator,
                                  ArtifactRejectionService artifactRejectionService,
                                  GeneratedFileStore generatedFileStore,
                                  CodeGenChangePlanRepository changePlanRepository,
                                  CodeGenChangePlanItemRepository changePlanItemRepository,
                                  PlatformTransactionManager transactionManager) {
        this.requirementRepository = requirementRepository;
        this.userStoryRepository = userStoryRepository;
        this.aiGateway = aiGateway;
        this.modelArtifactAdapter = modelArtifactAdapter;
        this.reqRepoLinkRepository = reqRepoLinkRepository;
        this.repoRepository = repoRepository;
        this.repoService = repoService;
        this.contextRetriever = contextRetriever;
        this.gitLabSyncService = gitLabSyncService;
        this.concurrencyService = concurrencyService;
        this.conflictPrecheckService = conflictPrecheckService;
        this.repoMemoryChunkRepository = repoMemoryChunkRepository;
        this.repoMemoryIndexRepository = repoMemoryIndexRepository;
        this.publishOutboxService = publishOutboxService;
        this.mergeRequestComposer = mergeRequestComposer;
        this.modeResolver = modeResolver;
        this.commitMessageMetaBuilder = commitMessageMetaBuilder;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.codeGenClaimService = codeGenClaimService;
        this.gitIdentityResolver = gitIdentityResolver;
        this.commitIdentitySnapshotRepository = commitIdentitySnapshotRepository;
        this.auditLogService = auditLogService;
        this.idGenerator = idGenerator;
        this.artifactRejectionService = artifactRejectionService;
        this.generatedFileStore = generatedFileStore;
        this.changePlanRepository = changePlanRepository;
        this.changePlanItemRepository = changePlanItemRepository;
        this.failureTx = new TransactionTemplate(transactionManager);
        // REQUIRES_NEW：调用方（CrossRepoCoordinator.submitCrossRepo）带着事务，
        // 用默认的 REQUIRED 会加入它的事务，然后随它的异常一起回滚掉——等于没留痕。
        this.failureTx.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * 执行模式A 全链路（一需求多仓库 → 多任务）。
     *
     * <p><b>本方法刻意不带 {@code @Transactional}</b>：它内部有四次外部 HTTP 调用
     * （建分支、提交、回查提交作者、建 MR），把 HTTP 关在一个数据库事务里有两个具体后果——
     * 一是事务在整个网络往返期间持有连接（超时上限 30 秒，见 {@code app.gitlab.timeout-seconds}），
     * 二是任何一步失败都会把<b>任务行一起回滚掉</b>，用户只收到一个 500，回到页面看不到任何任务，
     * 既不知道哪个仓库失败、也不知道失败在哪一步，只能盲目重试。</p>
     *
     * <p>现在每次落库各自提交，失败时由 {@link #markTaskFailed} 用<b>独立事务</b>
     * （{@code REQUIRES_NEW}）写下 {@code FAILED} 状态与审计——之所以必须独立，
     * 是因为调用方 {@code CrossRepoCoordinator.submitCrossRepo} 仍带着事务，
     * 在它的事务里写的任何东西都会随异常一起消失。</p>
     *
     * @return 逐仓库的代码生成任务（终态 {@code REVIEWING}，已进入 ⑥ 代码评审）
     */
    public List<CodeGenTask> run(Long requirementId, List<Long> repoIds, Long operatorId, String operatorName) {
        return run(requirementId, repoIds, operatorId, operatorName, false);
    }

    /**
     * 同 {@link #run(Long, List, Long, String)}，但可显式跳过 ⑤ 的前置状态门禁。
     *
     * <p>{@code forceStageGate} 为 {@code true} 时，即使需求还没走完 ④ 特性故事确认也允许发起，
     * 但「跳过」这件事会同时写进审计与任务行（{@code stageGateBypassed} /
     * {@code stageGateBypassFrom}），页面事后能看到。</p>
     */
    public List<CodeGenTask> run(Long requirementId, List<Long> repoIds, Long operatorId, String operatorName,
                                 boolean forceStageGate) {
        Requirement requirement = requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        List<Long> targets = resolveRepoIds(requirementId, repoIds);
        if (targets.isEmpty()) {
            throw BusinessException.conflict("请先确认本需求涉及仓库（ReqRepoLink 为空，无法发起代码生成）");
        }

        CodeGenMode mode = modeResolver.resolve(CodeGenMode.PLATFORM);
        // 【P0-1】计划层：开关打开 **且** 模式A 才生效。
        // 模式B 的代码由本地 Agent 生成（LocalAgentGenCoordinator），平台没有"生成前"这个时刻可拦，
        // 这里判模式而不是只判开关，正是为了不让"开了开关但模式B 没反应"看起来像坏了（AC16）。
        ChangePlanScope planScope = (changePlanEnabled && mode == CodeGenMode.PLATFORM)
                ? ChangePlanScope.PLAN : ChangePlanScope.NONE;
        // 与状态机衔接：进入 ⑤ 代码生成+评审（幂等）。
        // 默认卡死：不合法的来源状态抛 409，不再静默放行——静默放行等于绕过 ④ 的人工确认，
        // 实测一次绕过烧掉 42.9 万 token 并直接推进了需求状态。
        StateMachineService.StageEntry stageEntry =
                modeResolver.enterCodeGenStage(requirement, operatorId, operatorName, forceStageGate);

        // 发起即留痕：这一次到底是谁、为哪个需求、打哪几个仓库、哪个模式。
        //
        // 之前创建任务这一步一行审计都不写，最早的痕迹是生成【之后】的 CODEGEN_PATH_BLOCKED。
        // 2026-11-14 有两次真实调用烧掉 484,097 token、仓库一行代码没进，事后要查「谁发起的」，
        // 审计里没有、任务行 registeredBy 是空、访问日志没开——最后只能靠当事人自己认领。
        //
        // 三个位置上的选择，都是为了这条留痕在失败时也留得下来：
        //   a) 写在 run() 而不是控制器：CrossRepoCoordinator.submitCrossRepo 直接调本方法，绕过控制器；
        //   b) 写在生成之前：生成失败的场景才是最需要知道「谁发起的」的场景；
        //   c) 用 logRequiresNew：submitCrossRepo 带 @Transactional，普通 log 会随外层回滚一起消失，
        //      而那正是「失败后查不到人」的成因（与 markTaskFailed 同一条理由）。
        //
        // repoIds 记解析【后】的真实目标，并单列 repoIdsFromRequest 区分「用户显式指定」与
        // 「由需求关联推出来」——两者在事后复盘里含义完全不同，混在一起看会以为是用户选的仓库。
        boolean repoIdsFromRequest = repoIds != null && !repoIds.isEmpty();
        auditLogService.logRequiresNew(requirement.getId(), operatorId, operatorName,
                "CODEGEN_TASK_CREATED",
                stageEntry.from() == null ? null : stageEntry.from().name(),
                stageEntry.requirement() == null || stageEntry.requirement().getStatus() == null
                        ? null : stageEntry.requirement().getStatus().name(),
                Map.of("mode", mode.name(),
                        "repoIds", targets,
                        "repoIdsFromRequest", repoIdsFromRequest,
                        "forceStageGate", forceStageGate,
                        "stageGateBypassed", stageEntry.bypassed()));

        String reqCode = requirement.getCode();
        String planCode = requirement.getPlanId() == null ? "PLAN" : String.valueOf(requirement.getPlanId());
        CodeGenConcurrencyService.LockHandle handle = concurrencyService.acquire(planCode, reqCode);
        try {
            String xrepoGroupId = "XREQ-" + requirement.getId();
            List<CodeGenTask> tasks = new ArrayList<>();
            for (Long repoId : targets) {
                try {
                    tasks.add(runOne(requirement, repoId, mode, handle.workspacePath(), xrepoGroupId,
                            operatorId, operatorName, stageEntry, planScope));
                } catch (RuntimeException e) {
                    // 失败必须先落到可见处再往外抛：否则用户只看到 500，页面上连「哪个仓库失败了」都没有
                    markTaskFailed(requirement.getId(), repoId, operatorId, operatorName, e);
                    throw e;
                }
            }
            return tasks;
        } finally {
            concurrencyService.release(handle);
        }
    }

    /**
     * 失败留痕：把该仓库最新的任务标成 {@code FAILED} 并写审计，两者都在<b>独立事务</b>里完成。
     *
     * <p><b>为什么必须 REQUIRES_NEW</b>：本方法可能被 {@code CrossRepoCoordinator.submitCrossRepo}
     * （带 {@code @Transactional}）间接调用，在当前事务里写下的状态会随上层异常一起回滚；
     * 那正是「失败后页面上什么都没有」的成因。独立事务提交后，即使用户立刻重试也能看到上一次为什么失败。</p>
     *
     * <p><b>为什么不无条件标 FAILED</b>：如果代码<b>已经推进仓库</b>（{@code commitSha} 有值）才在后续步骤失败，
     * 标成「失败」会反过来误导用户以为仓库里没有东西。这种情况保留实际状态，只在审计里如实记录后续步骤失败。</p>
     */
    private void markTaskFailed(Long requirementId, Long repoId, Long operatorId, String operatorName,
                                RuntimeException cause) {
        String reason = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
        try {
            CodeGenTask failed = failureTx.execute(status -> {
                CodeGenTask latest = codeGenTaskRepository.findByRequirementId(requirementId).stream()
                        .filter(t -> repoId.equals(t.getRepoId()))
                        // V52：必须限定"本次发起人的任务"。原先按「该仓库最新一条」取，
                        // 一旦同一需求下有两个人的产物，甲生成失败会把<b>乙</b>的任务标成 FAILED——
                        // 不报错、不告警，乙只会看到自己的任务莫名失败，然后去重试一个本该好的东西。
                        .filter(t -> operatorId != null && operatorId.equals(t.getOwnerId()))
                        .max((a, b) -> a.getId().compareTo(b.getId()))
                        .orElse(null);
                if (latest == null) {
                    return null;
                }
                if (latest.getCommitSha() == null || latest.getCommitSha().isBlank()) {
                    // 【没有 commit id ≠ 代码没进仓】提交已经发出去、结果未知时（outbox 落进
                    // SENDING/UNKNOWN），标 FAILED 是在用一句确定的话描述一件不确定的事：
                    // 用户会照着「失败」去重试，而重试提交是非幂等的，可能造出第二个 commit。
                    // 这种情况只能是「提交待核对」，让恢复任务按内容哈希去认领。
                    OutboxState outboxState = publishOutboxService.findByTaskId(latest.getId())
                            .map(CodegenPublishOutbox::getState)
                            .orElse(null);
                    if (outboxState != null && outboxState.commitMayHaveLanded()) {
                        latest.setStatus(CodeGenStatus.COMMIT_UNCONFIRMED);
                    } else {
                        latest.setStatus(CodeGenStatus.FAILED);
                    }
                }
                latest.setUpdatedAt(Instant.now());
                // 失败原因与留痕 id 必须一起落库：页面只说「失败」而说不出原因，
                // 用户唯一能做的就是瞎试。skillRunId 让「模型输出已保存」这句话有出处。
                if (latest.getErrorMessage() == null) {
                    latest.setErrorMessage(reason);
                }
                if (latest.getSkillRunId() == null && cause instanceof ArtifactGateBlockedException gate) {
                    latest.setSkillRunId(gate.skillRunId());
                }
                return codeGenTaskRepository.save(latest);
            });
            Map<String, Object> detail = new java.util.LinkedHashMap<>();
            detail.put("repoId", String.valueOf(repoId));
            detail.put("reason", reason);
            detail.put("pushed", failed != null && failed.getCommitSha() != null ? "true" : "false");
            detail.put("note", failed != null && failed.getCommitSha() != null
                    ? "代码已推送仓库，后续步骤失败；任务状态保留为实际进度，不标失败"
                    : failed != null && failed.getStatus() == CodeGenStatus.COMMIT_UNCONFIRMED
                    ? "提交结果未知（可能已进仓），任务标为提交待核对，待按内容哈希认领"
                    : "未产生提交，任务标为失败");
            auditLogService.logRequiresNew(requirementId, operatorId, operatorName,
                    "CODEGEN_TASK_FAILED",
                    failed == null || failed.getStatus() == null ? null : failed.getStatus().name(),
                    CodeGenStatus.FAILED.name(), detail);
        } catch (RuntimeException e) {
            // 留痕本身失败不能掩盖原始异常：原始失败才是用户要处理的问题
            log.error("写失败留痕时再次出错（原始异常将被继续抛出）：requirementId={} repoId={} cause={}",
                    requirementId, repoId, reason, e);
        }
    }

    private CodeGenTask runOne(Requirement requirement, Long repoId, CodeGenMode mode, String workspacePath,
                               String xrepoGroupId, Long operatorId, String operatorName,
                               StateMachineService.StageEntry stageEntry, ChangePlanScope planScope) {
        Repo repo = repoService.getOrThrow(repoId);
        String branchName = "feature/" + requirement.getCode();

        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(requirement.getId());
        task.setPlanId(requirement.getPlanId());
        task.setMode(mode);
        task.setRepoId(repoId);
        task.setBranchName(branchName);
        task.setWorkspacePath(workspacePath);
        task.setLockKey(CodeGenConcurrencyService.LOCK_PREFIX + requirement.getCode());
        task.setXrepoGroupId(xrepoGroupId);
        task.setRetryRound(0);
        task.setGitlabVerified(false);
        // 产物归属（V52）：同需求同仓库可以有多份产物，各属于发起人。
        // 不写这一列，后面"只看自己的产物"就无从判定，而 8 处 findByRequirementId
        // 会取到别人的任务（标失败、算就绪、收证据）。
        task.setOwnerId(operatorId);
        task.setOwnerName(operatorName);
        // 【V37】与模式B 同口径记基线：回查判「相对基线有没有交付」。取不到则 baseSha 为空，
        // 回查退化并如实说明（不让一次网络抖动把任务创建打挂）。
        GitLabSyncService.Baseline baseline = gitLabSyncService.resolveBaseline(repoId, operatorId);
        task.setBaseRef(baseline.ref());
        task.setBaseSha(baseline.sha());
        // 「本次跳过了 ④ 确认」落到任务行上：审计日志会被轮转，页面事后只能查任务行。
        // 没跳过时保持 null 而不是 false——「不知道」和「确认没跳过」是两件事。
        if (stageEntry != null && stageEntry.bypassed()) {
            task.setStageGateBypassed(Boolean.TRUE);
            task.setStageGateBypassFrom(stageEntry.from() == null ? null : stageEntry.from().name());
        }
        task.setStatus(CodeGenStatus.MODE_SELECTED);
        // 发起人：模式A 原来这里是空的（只有模式B 的「登记分支」会写 registeredBy），
        // 任务列表那一列永远是「-」，事后查不到是谁发起的这次真实调用。
        // registeredAt 故意不填：模式A 没有「登记分支」这个动作，给它编一个时间等于记录一件没发生的事；
        // 发起时间看 createdAt 与上面那条 CODEGEN_TASK_CREATED 审计。
        task.setRegisteredBy(operatorName);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        task = codeGenTaskRepository.save(task);

        // 【P0-1】计划模式：建完任务行、拿到上下文就停在这里，不生成、不推送。
        // 早退点选在「① 上下文」之后、「② 生成」之前——②之后每一步都依赖"真的生成了什么"，
        // 插在那些位置等于要构造一套假产物（现状地图 §2.3）。
        if (planScope != null && planScope.planOnly()) {
            return createChangePlan(requirement, repo, task, operatorId, operatorName);
        }
        return publishInto(requirement, repo, repoId, task, mode, xrepoGroupId, branchName,
                operatorId, operatorName, planScope);
    }

    /**
     * ⑤ 的后半程：<b>生成 → 冲突预检 → 落库 → 身份解析 → 建分支/提交/建 MR</b>。
     *
     * <h3>为什么从 {@code runOne} 切出来</h3>
     * <p>P0-1 的确认动作要"在已存在的任务上继续跑后半程"：任务行在出计划时就建好了，
     * 确认之后不能重新建一条（那会出现两条任务、且计划指向的那条永远停在计划态）。
     * 把后半程做成独立方法，两条入口（直接生成 / 确认后生成）共用同一段代码，
     * 而不是复制一份——复制的那份迟早会漏掉一次修复。</p>
     *
     * <h3>切分的纪律（等价性判据）</h3>
     * <p>方法体是<b>原样搬移</b>，一行未改：不放宽校验、不调整顺序、不合并审计。
     * {@code PlatformGenExtractTest#j04_publishOrderUnchanged} 用 InOrder 盯住
     * "落库 → 建分支"的相对顺序，防止某次重构把两步顺序调换（那会让提交的内容与库里的不一致）。</p>
     */
    private CodeGenTask publishInto(Requirement requirement, Repo repo, Long repoId, CodeGenTask task,
                                    CodeGenMode mode, String xrepoGroupId, String branchName,
                                    Long operatorId, String operatorName, ChangePlanScope planScope) {
        // ① 组装上下文（档案锁定仓库/模块 → RAG 取片段）
        String query = requirement.getTitle() + " "
                + (requirement.getContentText() == null ? "" : requirement.getContentText());
        List<com.bank.aird.service.repo.RepoRetrievalStrategy.RetrievalHit> hits =
                contextRetriever.retrieve(repoId, null, query);
        int hitCount = hits.size();

        // ② 容器内生成多文件（真实模型产物；路径与内容在这里就判完，不可信即整批阻断）
        //    阶段名如实取 SKILL 层的 CODE_GENERATE：⑤ 的生成与评审是两次独立调用，
        //    这里要的是「生成」，不是「评审」。
        ArtifactOutcome outcome = generateArtifacts(requirement, repo, task, operatorId, operatorName);
        List<GenArtifact> artifacts = outcome.artifacts();

        // 【P0-1】计划范围过滤：确认清单之外的一律丢弃并记账。
        // 位置是刻意的：必须在冲突预检与 saveForTask **之前**——晚一步，越界文件已经进库，
        // 导出补丁包会带上它，而"未勾选的文件逐字节不动"这句话就不成立了。
        // 空清单（开关关闭 / 非计划路径）时 filter 返回**同一个引用**，一个字节都不动。
        if (planScope != null && planScope.hasKeepPaths()) {
            PlanScopeFilter.Result filtered = PlanScopeFilter.filter(artifacts, planScope.keepPaths());
            if (filtered.hasDiscarded()) {
                artifacts = filtered.kept();
                recordDiscardedFromPlan(requirement, task, filtered.discarded(), operatorId, operatorName);
            }
            if (artifacts.isEmpty()) {
                // 计划内一个都没产出：不能往下走。往下走会得到"生成成功但产物为空"，
                // 而 saveForTask 空列表等于把该任务已有产物整批删掉（它是整任务替换语义）。
                throw BusinessException.conflict(
                        "模型没有产出任何计划内的文件（确认保留的 " + planScope.keepPaths().size()
                                + " 个文件全部未返回），本次未落库任何产物。");
            }
        }

        // ③ 冲突预检 → conflictReportJson
        List<ConflictPrecheckService.GenFile> genFiles = artifacts.stream()
                .map(a -> new ConflictPrecheckService.GenFile(a.filePath(), a.className(), a.apiChange()))
                .toList();
        ConflictPrecheckService.ConflictReport report =
                conflictPrecheckService.precheck(repoId, requirement.getId(), genFiles);
        task.setConflictReportJson(report.toJson());
        task.setStatus(CodeGenStatus.GENERATED);
        // 留痕 id：成功路径也要写。前端靠它去 GET /api/v1/ai/executions/{id} 读本次的
        // aiMode / modelName / token——任务表本身没有这两列，也没有反向的「任务→留痕」外键
        //（skill_execution_log 没有 task_id 列）。
        // 只在为空时写，与失败路径 markTaskFailed 里的写法对齐：已记下的那条才是指向原因的线索。
        if (task.getSkillRunId() == null) {
            task.setSkillRunId(outcome.skillRunId());
        }
        task.setUpdatedAt(Instant.now());
        task = codeGenTaskRepository.save(task);

        // ③.5 产物落库（V42）：**必须在任何外部调用之前**
        // 为什么在这里而不是 push 之后：路径C 下 push 根本不会发生（身份/凭据 fail-closed 直接阻断），
        // 而"人在本地提交"恰恰需要这些内容。写在 push 之后，最需要素材的那条路径反而是空的。
        // 失败会抛（DB 写不进去就没法保证"平台给的"与"人提交的"可比），由外层统一收口。

        generatedFileStore.saveForTask(task.getId(), artifacts);

        // ③.6 【平台代推送开关】默认关闭：生成完就停，产物已落库，人在本地提交。
        //
        // 为什么短路点刻意选在"落库之后、任何 Git 调用之前"：
        //   ① 往前一步（落库前）→ 补丁包没有素材，默认路径导出的包是空的；
        //   ② 往后一步（身份解析之后）→ 未绑个人凭据的人会被 fail-closed 挡住，
        //      而这条路上根本不需要凭据——他压根不推。挡住他等于用一个不存在的风险拒绝一次生成。
        // 因此这里 return 出去的形态是「已生成、无分支、无 sha」，这是<正常终态>，不是失败。
        if (!platformPushEnabled) {
            auditLogService.log(requirement.getId(), operatorId, operatorName,
                    "CODEGEN_PUSH_SKIPPED", CodeGenStatus.GENERATED.name(), CodeGenStatus.GENERATED.name(),
                    Map.of("repoId", String.valueOf(repoId),
                            "fileCount", String.valueOf(artifacts.size()),
                            "reason", "平台代推送已关闭（app.codegen.platform-push-enabled=false）",
                            "next", "导出补丁包 → 本机提交推送 → 回平台核对提交"));
            log.info("平台代推送已关闭，停在已生成：taskId={} repoId={} files={}",
                    task.getId(), repoId, artifacts.size());
            return task;
        }

        // ④ 建分支 → 提交产物 → 建 MR
        // T10 关键接线 + P0 修复：模式A 提交前先解析该仓库牵头人提交身份（3 级取值）
        // → 强校验（域白名单 + gitEmailVerified，未通过即阻断，绝不静默跳过）→ 取该牵头人个人凭据（路径A）。
        // 【P0 fail-closed】未绑定个人凭据 → resolve() 抛 IdentityUnresolvedException 直接<b>阻断本任务</b>
        // （不建分支 / 不提交 / 不建 MR），并留审计（REQUIRES_NEW：外层事务回滚也保留留痕）；
        // 绝不「WARN 后继续」并回退为「用服务账号代 push」（60-3 默认禁止）。
        ResolvedIdentity identity;
        try {
            identity = gitIdentityResolver.resolve(repoId, requirement.getId());
        } catch (IdentityUnresolvedException e) {
            log.warn("提交身份阻断（fail-closed，不代 push）：repoId={} requirementId={} checkResult={} reason={}",
                    repoId, requirement.getId(), e.getCheckResult(), e.getMessage());
            auditLogService.logRequiresNew(requirement.getId(), operatorId, operatorName,
                    "CODEGEN_IDENTITY_BLOCKED", CodeGenStatus.GENERATED.name(), CodeGenStatus.BLOCKED.name(),
                    Map.of("repoId", String.valueOf(repoId),
                            "checkResult", e.getCheckResult().name(),
                            "guidance", e.getMessage()));
            throw e;
        }
        CommitPublisher.CommitResult commit;
        // outbox 行在 try 外持有：建 MR 在 try/finally 之后（凭据已在 finally 里清空），
        // 而事务 4 要写它，所以作用域必须跨过 finally。
        CodegenPublishOutbox outbox = null;
        try {
            List<CommitPublisher.FileBlob> blobs = toFileBlobs(artifacts, indexedPaths(repoId));
            // commit message 元数据：模型名/技能名/版本都来自刚才那次模型调用的 AiRunMeta，
            // 与 skill_execution_log.model_name 同源。写死 "template-local" 会让提交历史说一件
            // 不存在的事——评审时看到「模型 template-local」会以为根本没调模型。
            CommitMessageMetaBuilder.SkillMeta skillMeta = outcome.skillMeta();
            CommitMessageMetaBuilder.CommitIdentity metaIdentity = new CommitMessageMetaBuilder.CommitIdentity(
                    identity.authorName(), identity.authorEmail(), null, null);
            String message = commitMessageMetaBuilder.build(requirement.getTitle(), requirement.getCode(), mode,
                    skillMeta, metaIdentity,
                    "模式A 平台自动生成（模型产出 " + artifacts.size() + " 个文件，命中片段 "
                            + hitCount + " 条）");
            // ================= 事务 1：先把「打算提交什么」落成库里的事实 =================
            // 顺序刻意如此：开单必须在任何外部调用<b>之前</b>。理由见 PublishOutboxService 的 javadoc——
            // 没有这行，进程在 HTTP 中途崩掉时程序只能猜，而两种猜法都会骗人。
            outbox = publishOutboxService.open(
                    task.getId(), requirement.getId(), repoId, branchName, repo.getDefaultBranch(),
                    toOutboxFiles(blobs));

            // ================= 事务 2：先落地 SENDING，再打网络 =================
            // 【关键约束，别调换这两行的顺序】markSending 必须<b>真提交进库</b>之后才能发 HTTP。
            // 它是崩溃后唯一能说明「可能已经提交了」的证据；顺序反了，这行永远不会存在，
            // 恢复任务也就无从知道有过这次尝试——outbox 立即退化成装饰品。
            publishOutboxService.markSending(outbox.getId());

            // ================= 事务外：建分支（幂等） =================
            // 【为什么建分支在 markSending 之后】它也是一次外部调用：分支可能已经建出来了，
            // 而调用方只看到异常。放在 markSending 之前的话，失败时 outbox 停在 PENDING，
            // 而 PENDING 的语义是「还没打过网络」——恢复任务不认它，这一行就永远没人管。
            // 挪到 SENDING 之后，这一行落进「状态存疑」，回查时会连分支一起核（建分支本身幂等）。
            gitLabSyncService.createBranch(repoId, branchName, null);

            // ================= 事务外：唯一的外部写调用 =================
            try {
                // author 注入为牵头人；路径A 携带本人凭据（push 账号 = 牵头人本人）；
                // 路径B pushCredential=null → 回退服务账号 Token（committer = 服务账号，如实记录于快照）
                commit = gitLabSyncService.commitFiles(repoId, branchName, blobs, message,
                        identity.author(), identity.pushCredential());
            } catch (RuntimeException e) {
                // 失败也要落进 outbox：否则库里永远停在 SENDING，恢复任务会去回查，
                // 而这次其实<b>明确失败</b>了——那是把「已知」重新变成「未知」。
                publishOutboxService.markFailed(outbox.getId(), classifyPublishFailure(e), e.getMessage());
                throw e;
            }
            // 【第二层防线】上游返回 2xx 却没有 commit id（响应被代理改写 / 空体 / 版本差异）时，
            // 这一层必须拦住：sha 为空说明<b>我们无法证明代码真的进了仓库</b>，绝不能据此标「已推送分支」。
            // 第一层防线（GitLabApiClient.call 非 2xx 抛错）挡不住这种「成功但空」的形态。
            // 留痕走 REQUIRES_NEW：外层事务回滚后用户仍能在审计里看到到底哪一步没成。
            if (commit == null || commit.sha() == null || commit.sha().isBlank()) {
                log.error("提交结果不可信（sha 为空，按失败处理）：repoId={} requirementId={} branch={} fileCount={}",
                        repoId, requirement.getId(), branchName, commit == null ? -1 : commit.fileCount());
                auditLogService.logRequiresNew(requirement.getId(), operatorId, operatorName,
                        "CODEGEN_COMMIT_UNVERIFIED", CodeGenStatus.GENERATED.name(), CodeGenStatus.BLOCKED.name(),
                        Map.of("repoId", String.valueOf(repoId),
                                "branch", branchName,
                                "fileCount", String.valueOf(commit == null ? 0 : commit.fileCount()),
                                "reason", "提交返回成功但缺少 commit id，无法证明代码已入仓"));
                // 【为什么是 UNKNOWN 而不是 FAILED_TERMINAL】请求发出去了、也回来了，所以不是
                // 「还在路上」；但返回里没有任何东西能证明代码进了仓库，所以也不是「成功」。
                // 归成终态等于关掉唯一能查清它的路径——恢复任务会按内容哈希去分支上核对，
                // 查到一致就认领，查不到才谈重投。这条路必须留着。
                publishOutboxService.markUnconfirmed(outbox.getId(),
                        "上游返回成功但缺少 commit id，无法证明代码已入仓");
                throw new BusinessException(502,
                        "代码提交未获确认：仓库未返回 commit id，本次提交不能视为成功。"
                                + "请到仓库确认该分支是否已有内容，再决定重试。");
            }
            // ================= 事务 3：结果落地 =================
            publishOutboxService.markCommitted(outbox.getId(), commit.sha());
            task.setCommitSha(commit.sha());
            task.setStatus(CodeGenStatus.PUSHED);
            task.setUpdatedAt(Instant.now());
            task = codeGenTaskRepository.save(task);

            // 【P1-2 快照如实】回查真实 commit 的 committer（路径A=牵头人本人；路径B=服务账号），
            // 写入快照的 committer 字段 —— 杜绝「per-op 记牵头人、真实为服务账号」的审计失真。
            GitLabSyncService.CommitAuthorInfo actual = gitLabSyncService.getCommitAuthor(repoId, commit.sha());
            String committerName = (actual.exists() && actual.committerName() != null)
                    ? actual.committerName() : identity.committerName();
            String committerEmail = (actual.exists() && actual.committerEmail() != null)
                    ? actual.committerEmail() : identity.committerEmail();

            // 提交身份快照（审计，对齐 07 §15.2.3 / §16.7.1）
            Long snapshotId = recordIdentitySnapshot(requirement, repoId, task, identity, skillMeta,
                    commitMessageMetaBuilder.trailers(requirement.getCode(), mode, skillMeta, metaIdentity),
                    commit.sha(), committerName, committerEmail);
            task.setIdentitySnapshotId(snapshotId);
            task = codeGenTaskRepository.save(task);
        } finally {
            // 用后立即清空内存中的明文凭据（§16.3.6）
            identity.clearSecret();
        }

        // ================= 事务 3.5：MR 阶段起跑 =================
        // 建 MR 同样是一次 HTTP：不发这一步就发，进程崩在这里库里只剩 COMMITTED，
        // 恢复任务认不出「代码在仓里但 MR 没建」，用户看到「已推送分支」却没有 review 入口。
        if (outbox != null) {
            publishOutboxService.markMrPending(outbox.getId());
        }
        MrResult mr = createMr(requirement, repo, branchName, report, xrepoGroupId);
        // ================= 事务 4：MR 已建 =================
        if (outbox != null) {
            publishOutboxService.markMrCreated(outbox.getId(), mr.iid(), mr.url());
        }
        task.setMrIid(mr.iid());
        task.setMrUrl(mr.url());
        task.setStatus(CodeGenStatus.MR_CREATED);
        task.setUpdatedAt(Instant.now());
        task = codeGenTaskRepository.save(task);

        auditLogService.log(requirement.getId(), operatorId, operatorName, "CODEGEN_PLATFORM_MR_CREATED",
                CodeGenStatus.PUSHED.name(), CodeGenStatus.MR_CREATED.name(),
                Map.of("repoId", repoId, "branch", branchName, "mrIid", String.valueOf(mr.iid()),
                        "conflictTotal", report.total()));

        // 收尾（T05）：MR 创建成功后继续推进至 REVIEWING —— 表示「已进入⑥代码评审环节，
        // 等待牵头人在 GitLab approve 认领」。
        // ⚠️ 重要边界：REVIEWING 下 requirement 仍停留 CODE_GEN_REVIEWING（⑤）；
        // 认领卡点（ClaimGate）属 T08，未 approve 不得推进到 ⑦（UNIT_TEST_VERIFYING）。
        task.setStatus(CodeGenStatus.REVIEWING);
        task.setUpdatedAt(Instant.now());
        task = codeGenTaskRepository.save(task);

        auditLogService.log(requirement.getId(), operatorId, operatorName, "CODEGEN_PLATFORM_REVIEWING",
                CodeGenStatus.MR_CREATED.name(), CodeGenStatus.REVIEWING.name(),
                Map.of("repoId", repoId, "branch", branchName, "mrIid", String.valueOf(mr.iid()),
                        "note", "已进入⑥代码评审；牵头人 approve 认领（ClaimGate）属 T08，需求仍停留 CODE_GEN_REVIEWING"));
        // T08：建 MR 成功后进入认领卡点（卡点⑥，阶段⑤尾段）——置 WAIT_APPROVE、记等待起始时间、待办（§18.2）
        codeGenClaimService.enterClaimGate(task.getId());
        return task;
    }

    /**
     * 按已确认的改动计划继续生成（P0-1 的「确认后」那一段）。
     *
     * <h3>为什么锁要在这里重新取</h3>
     * <p>出计划时 {@code run()} 已经返回，锁在它出口就释放了（现状地图 §4.2）。
     * 确认不是"接着上次的执行栈"，而是<b>一次新的受锁保护的执行</b>——
     * 不重新取锁，两个人同时确认就能产生两次生成、两份 token。</p>
     *
     * <h3>为什么任务状态先置 {@code PLAN_CONFIRMED}</h3>
     * <p>让人在库里能查到"这份计划确实被人确认过、生成确实开始过"。生成失败会转 {@code FAILED}，
     * 那是另一层事实；两个状态各自说自己那一层，不互相覆盖。</p>
     *
     * @param taskId     计划所属任务
     * @param keepPaths  确认保留的路径（生成时清单外一律丢弃；<b>服务层已保证非空且是子集</b>）
     * @param operatorId 操作人
     * @param operatorName 操作人姓名
     * @return 生成并推送完成后的任务（终态通常 {@code REVIEWING}）
     */
    public CodeGenTask continueWithConfirmedPlan(Long taskId, List<String> keepPaths,
                                                 Long operatorId, String operatorName) {
        CodeGenTask task = codeGenTaskRepository.findById(taskId)
                .orElseThrow(() -> BusinessException.notFound("代码生成任务不存在: " + taskId));
        // 先取成 final 局部变量：下面的 task 会被 save() 的返回值重新赋值，
        // 直接在 lambda 里引用 task 会编译不过（"必须是最终变量"）。
        Long requirementId = task.getRequirementId();
        Requirement requirement = requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        Repo repo = repoService.getOrThrow(task.getRepoId());

        task.setStatus(CodeGenStatus.PLAN_CONFIRMED);
        task.setUpdatedAt(Instant.now());
        task = codeGenTaskRepository.save(task);

        String reqCode = requirement.getCode();
        String planCode = requirement.getPlanId() == null ? "PLAN" : String.valueOf(requirement.getPlanId());
        CodeGenConcurrencyService.LockHandle handle = concurrencyService.acquire(planCode, reqCode);
        try {
            return publishInto(requirement, repo, task.getRepoId(), task,
                    task.getMode() == null ? CodeGenMode.PLATFORM : task.getMode(),
                    task.getXrepoGroupId() == null ? "XREQ-" + requirement.getId() : task.getXrepoGroupId(),
                    task.getBranchName() == null ? "feature/" + reqCode : task.getBranchName(),
                    operatorId, operatorName, ChangePlanScope.keep(keepPaths));
        } catch (RuntimeException e) {
            // 与 run() 同一口径：失败必须先落到可见处（独立事务），再往外抛。
            markTaskFailed(requirement.getId(), task.getRepoId(), operatorId, operatorName, e);
            throw e;
        } finally {
            concurrencyService.release(handle);
        }
    }

    /**
     * 记下"模型多改的、被计划丢弃的"文件（P0-1）。
     *
     * <p><b>为什么一定要记账，而不是静默丢掉</b>：这批路径是模型真实意图的一部分。
     * 丢掉不记，用户下次还会遇到同一个"少了几个文件"的疑问，而平台没有任何线索可查。
     * 与 P0-2 的 {@code extraDiscarded} 是同一条口径：<b>丢弃可以，不能无声。</b></p>
     *
     * <p><b>为什么写进计划行而不是 {@code errorMessage}</b>：{@code error_message} 是"任务失败原因"，
     * 而这一次是<b>成功</b>的。写进去会让一个成功的任务在列表里显示成失败，
     * 用户会去重新生成——白花钱正是本需求要省下的那笔。</p>
     */
    private void recordDiscardedFromPlan(Requirement requirement, CodeGenTask task,
                                         List<String> discarded, Long operatorId, String operatorName) {
        String column = truncateJoined(discarded);
        try {
            changePlanRepository.findByTaskId(task.getId()).ifPresent(plan -> {
                plan.setExtraDiscarded(column);
                plan.setUpdatedAt(Instant.now());
                changePlanRepository.save(plan);
            });
        } catch (RuntimeException e) {
            // 记账失败不能让一次已经成功的生成变成 500：产物是真的，账可以补人工查审计。
            log.error("写改动计划的越界清单失败（生成本身已继续）：taskId={} discarded={}",
                    task.getId(), discarded, e);
        }
        auditLogService.logRequiresNew(requirement.getId(), operatorId, operatorName,
                "CODEGEN_CHANGE_PLAN_EXTRA_DISCARDED", CodeGenStatus.GENERATED.name(),
                CodeGenStatus.GENERATED.name(),
                Map.of("taskId", String.valueOf(task.getId()),
                        "count", String.valueOf(discarded.size()),
                        "paths", discarded));
    }

    /**
     * 越界路径压成列值：{@code 、}分隔，超 {@code code_gen_plan.extra_discarded} 列宽时截断并写「等 N 个」。
     *
     * <p>与 V46 的 {@code file_retry_extra_files} 同一条规则（含理由）：不截断会在 MySQL 严格模式下抛错，
     * 让一次<b>成功</b>的生成因为"记账太长"而失败；而截断后不写"还有几个"，
     * 读的人会以为清单是完整的。</p>
     */
    private static String truncateJoined(List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return "";
        }
        final int max = 2000;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < paths.size(); i++) {
            String next = (sb.length() == 0 ? "" : "、") + paths.get(i);
            String suffix = "等 " + paths.size() + " 个";
            if (sb.length() + next.length() + suffix.length() > max) {
                sb.append("等 ").append(paths.size() - i).append(" 个");
                break;
            }
            sb.append(next);
        }
        return sb.length() <= max ? sb.toString() : sb.substring(0, max);
    }

    /**
     * 出改动计划（P0-1）：<b>逐故事调一次模型，只要清单，不生成任何文件</b>。
     *
     * <h3>为什么逐故事调</h3>
     * <p>与 {@code generateArtifacts} 同一条理由：模型的输入单位是故事。
     * 一次塞进三个故事，产出的路径会互相串（{@code unknown-0} 就是这么来的），
     * 而且失败范围说不清是哪个故事。</p>
     *
     * <h3>校验口径：不信就整批拒绝，不落半份计划</h3>
     * <ul>
     *   <li>路径不可信（空 / 绝对路径 / 含 {@code ..}）→ 整批拒绝。
     *       跳过它继续写，用户会看到一份"少了几个文件"的计划，而他不知道少了；
     *       生成时那几个文件因为不在清单里，<b>反而会被丢弃</b>——错一次，错两处。</li>
     *   <li>{@code storyId} 给了但不在本需求下 → 整批拒绝（它说明模型把别的需求的东西混进来了）。</li>
     *   <li>全部故事合计 0 条 → 任务 {@code FAILED}，文案要说"没有给出任何要改的文件"，
     *       不能说"计划已确认、无需改动"（那是把一次失败说成一次成功）。</li>
     * </ul>
     *
     * <h3>为什么状态是 {@code PLAN_PENDING} 而不是 {@code GENERATED}</h3>
     * <p>此状态下产物为零。写 {@code GENERATED} 会让页面显示"已生成"，
     * 而用户点开产物列表是空的——那是本轮 P0-2 反复强调过的那类「说了一件没发生的事」。</p>
     */
    private CodeGenTask createChangePlan(Requirement requirement, Repo repo, CodeGenTask task,
                                         Long operatorId, String operatorName) {
        List<UserStory> stories = userStoryRepository.findByRequirementId(requirement.getId());
        if (stories == null || stories.isEmpty()) {
            // 与 generateArtifacts 同一条 fail-closed：没有故事就没有"要实现什么"，计划也无从谈起。
            throw BusinessException.conflict(
                    "本需求还没有确认的特性故事，无法生成改动计划。请先完成 ④ 特性故事拆分与确认。");
        }
        java.util.Set<Long> requirementStoryIds = stories.stream()
                .map(UserStory::getId).filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());

        // 路径去重按首次出现：两个故事都要改同一个文件时，计划里只留一行。
        // 不合并会把 (plan_id, file_path) 的唯一约束撞掉——那是一次 500，而不是一条提示。
        java.util.LinkedHashMap<String, Object[]> byPath = new java.util.LinkedHashMap<>();
        Long lastRunId = null;
        String lastModel = null;
        for (UserStory story : stories) {
            AiCallContext ctx = new AiCallContext(SkillStageEnum.CODE_GENERATE, MergedStageEnum.CODE_GEN_REVIEW,
                    requirement.getId(), null, 0, task.getId()).withPlanOnly(true);
            AiResult<List<Map<String, Object>>> result = aiGateway.planFiles(ctx, requirement, story);
            if (result == null || result.value() == null) {
                throw BusinessException.badRequest("模型没有返回改动计划（故事 " + story.getCode() + "）");
            }
            if (result.meta() != null) {
                lastRunId = result.meta().runId() == null ? lastRunId : result.meta().runId();
                lastModel = result.meta().modelName() == null ? lastModel : result.meta().modelName();
            }
            for (Map<String, Object> item : result.value()) {
                // 【别用 String.valueOf(item.get(...))】它把 null 变成字符串 "null"：
                // 模型没给 intent 时，库里会存下 "null" 这四个字母，而页面会显示"null"——
                // 那不是"未说明"，是一句假话。必须先判 null 再取值。
                Object rawName = item == null ? null : item.get("fileName");
                if (rawName == null && item != null) {
                    rawName = item.get("path");
                }
                String path = rawName == null ? null : trimToNull(String.valueOf(rawName));
                if (!isTrustedPlanPath(path)) {
                    throw BusinessException.conflict("模型给出的改动计划里有不可信的路径（" + rawName
                            + "），已整批拒绝。本次没有生成任何文件，请重新发起。");
                }
                Object rawStory = item.get("storyId");
                Long storyId = rawStory == null ? story.getId() : parseLong(rawStory);
                if (storyId != null && !requirementStoryIds.contains(storyId)) {
                    throw BusinessException.conflict("模型给出的改动计划引用了不属于本需求的故事（storyId="
                            + storyId + "），已整批拒绝。本次没有生成任何文件，请重新发起。");
                }
                Object rawIntent = item.get("intent");
                String intent = rawIntent == null ? null : trimToNull(String.valueOf(rawIntent));
                byPath.putIfAbsent(path, new Object[]{
                        path, intent, storyId, normalizeChangeType(item.get("changeType"))});
            }
        }

        if (byPath.isEmpty()) {
            // 这里是"模型什么都没给"，不是"不需要改"。两者引导完全不同，文案不能混。
            throw BusinessException.conflict(
                    "模型没有给出任何要改的文件，本次没有生成计划，也没有生成代码。请重新发起或改用整任务生成。");
        }

        Instant now = Instant.now();
        CodeGenChangePlan plan = new CodeGenChangePlan();
        plan.setId(idGenerator.nextId());
        plan.setTaskId(task.getId());
        plan.setStatus(CodeGenChangePlan.PENDING);
        plan.setSkillRunId(lastRunId);
        plan.setModelName(lastModel);
        plan.setCreatedAt(now);
        plan.setUpdatedAt(now);
        plan = changePlanRepository.save(plan);

        List<CodeGenChangePlanItem> items = new ArrayList<>(byPath.size());
        for (Object[] row : byPath.values()) {
            CodeGenChangePlanItem item = new CodeGenChangePlanItem();
            item.setId(idGenerator.nextId());
            item.setPlanId(plan.getId());
            item.setFilePath((String) row[0]);
            item.setIntent((String) row[1]);
            item.setStoryId((Long) row[2]);
            item.setChangeType((String) row[3]);
            item.setKept(Boolean.TRUE);
            items.add(item);
        }
        changePlanItemRepository.saveAll(items);

        task.setStatus(CodeGenStatus.PLAN_PENDING);
        if (task.getSkillRunId() == null) {
            task.setSkillRunId(lastRunId);
        }
        task.setUpdatedAt(Instant.now());
        task = codeGenTaskRepository.save(task);

        // 留痕：谁发起的、出了几个文件、哪个故事。计划本身可查，但"这次调用花了多少"只有留痕里有。
        auditLogService.logRequiresNew(requirement.getId(), operatorId, operatorName,
                "CODEGEN_CHANGE_PLAN_CREATED", CodeGenStatus.MODE_SELECTED.name(),
                CodeGenStatus.PLAN_PENDING.name(),
                Map.of("taskId", String.valueOf(task.getId()),
                        "planId", String.valueOf(plan.getId()),
                        "repoId", String.valueOf(repo.getId()),
                        "fileCount", String.valueOf(items.size()),
                        "storyCount", String.valueOf(stories.size())));
        return task;
    }

    /** 计划路径可信判定：仓库内相对路径，非绝对、无上跳。**不猜**，不可信就整批拒绝。 */
    private static boolean isTrustedPlanPath(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        if (path.startsWith("/") || path.startsWith("\\") || path.contains("..")) {
            return false;
        }
        return path.contains("/") || path.contains(".");
    }

    /** 变更类型归一；不认识的取值按 {@code update} 记账，不让一个拼写把整份计划打挂。 */
    private static String normalizeChangeType(Object raw) {
        String v = raw == null ? null : String.valueOf(raw).trim().toLowerCase(java.util.Locale.ROOT);
        if ("create".equals(v) || "add".equals(v) || "new".equals(v)) {
            return "create";
        }
        if ("delete".equals(v) || "remove".equals(v)) {
            return "delete";
        }
        return "update";
    }

    private static Long parseLong(Object raw) {
        if (raw instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(raw).trim());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    /**
     * 写提交身份快照（审计 + 模式B 校验，对齐 07 §15.2.3 / §16.7.1）。
     *
     * <p>{@code injectedByPlatform} 口径（对齐 §24 第 23 条）：<b>路径A=false（本人 push）/ 路径B=true（服务账号注入）</b>。
     * 本 P0 修复后，路径C 命中即阻断、不会到达本处；{@code committer} 以<b>实际 push 回查结果</b>为准
     * （路径A=牵头人本人；路径B=服务账号），确保快照与真实一致（P1-2）。</p>
     *
     * @param committerName  实际 committer 姓名（回查）
     * @param committerEmail 实际 committer 邮箱（回查）
     * @return 快照 id
     */
    private Long recordIdentitySnapshot(Requirement requirement, Long repoId, CodeGenTask task,
                                        ResolvedIdentity identity, CommitMessageMetaBuilder.SkillMeta skillMeta,
                                        List<String> trailers, String commitSha,
                                        String committerName, String committerEmail) {
        CommitIdentitySnapshot snapshot = new CommitIdentitySnapshot();
        snapshot.setId(idGenerator.nextId());
        snapshot.setCodeGenTaskId(task.getId());
        snapshot.setRequirementId(requirement.getId());
        snapshot.setRepoId(repoId);
        snapshot.setMode(task.getMode());
        snapshot.setAuthorName(identity.authorName());
        snapshot.setAuthorEmail(identity.authorEmail());
        snapshot.setCommitterName(committerName);
        snapshot.setCommitterEmail(committerEmail);
        snapshot.setEmailDomain(identity.domain());
        snapshot.setCommitMessageMetaJson(JsonUtil.toJson(trailers));
        snapshot.setCommitSha(commitSha);
        snapshot.setInjectedByPlatform(identity.injectedByPlatform());
        snapshot.setResolvedLeaderId(identity.leaderId());
        snapshot.setLeaderSource(identity.leaderSource());
        snapshot.setCheckResult(IdentityCheckResult.OK);
        commitIdentitySnapshotRepository.save(snapshot);
        auditLogService.log(requirement.getId(), null, "SYSTEM", "CODEGEN_IDENTITY_SNAPSHOT",
                null, String.valueOf(task.getStatus()),
                Map.of("taskId", task.getId(), "repoId", String.valueOf(repoId),
                        "path", identity.path().name(), "injectedByPlatform",
                        String.valueOf(identity.injectedByPlatform()),
                        "committer", String.valueOf(committerName),
                        "leaderId", String.valueOf(identity.leaderId()),
                        "skill", skillMeta == null ? "" : skillMeta.skillName()));
        return snapshot.getId();
    }

    /**
     * 建 MR。
     *
     * <p>标题与描述交给 {@link MergeRequestComposer}：MR 现在有两个产出口（正常链路 + 恢复任务补建），
     * 文案只留一份，否则补建出来的 MR 与正常建出来的会不一样。</p>
     *
     * <p><b>建之前先查一次</b>「这个分支上是否已有 open MR」：建 MR 在 HTTP 层面不幂等，
     * 「上次其实建成功了、只是没等到响应」时不查再建，同一需求就会长出两条评审线，
     * 认领的人不知道哪条算数。查到就认领那个 iid，而不是再造一个。</p>
     */
    private MrResult createMr(Requirement requirement, Repo repo, String branchName,
                              ConflictPrecheckService.ConflictReport report, String xrepoGroupId) {
        var existing = gitLabSyncService.findOpenMrByBranch(repo.getId(), branchName);
        if (existing != null && existing.exists() && existing.iid() != null) {
            log.info("[platform-gen] 分支上已有 open MR，复用而不新建 repo={} branch={} iid={}",
                    repo.getRepoKey(), branchName, existing.iid());
            return new MrResult(existing.iid(), existing.webUrl());
        }
        String title = mergeRequestComposer.title(requirement, repo);
        String desc = mergeRequestComposer.description(requirement,
                report == null ? null : report.toJson(), xrepoGroupId);
        var mr = gitLabSyncService.createMergeRequest(repo.getId(), branchName, null, title, desc);
        return new MrResult(mr.iid(), mr.webUrl());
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

    /**
     * ⑤ 的产物来源：<b>模型的真实输出</b>，经 {@link ModelArtifactAdapter} 逐条校验后转成待提交文件。
     *
     * <p><b>这里为什么要按特性故事逐个调</b>：模型的输入单位是故事，不是需求。一个需求下若有
     * 3 个故事，一次性把所有故事塞进一次调用，模型会自己在产出的文件名里混编（{@code unknown-0}
     * 就是这么来的），而且某一段失败时整批都要重来。逐故事调用之后，失败范围是「哪个故事」，
     * 用户在页面上认得出这是什么。</p>
     *
     * <p><b>没有故事就 fail-closed</b>：④ 特性故事拆完并确认是 ⑤ 的产品前置条件，平台不该替用户
     * 跳过它。若无条件放行，模型会在「不知道要实现什么」的前提下凭空造代码，而页面上显示「已生成」——
     * 那是最糟的一种成功。</p>
     *
     * <p><b>为什么这里不接 {@code hits}</b>：RAG 片段作为提示词上下文由 {@code RealAiGateway}
     * 在内部装配（{@code PromptAssembler}），协调器只需要把「需求 + 故事」给它。
     * 从前把 {@code hits} 拿来拼模板，正是因为那时还没有模型可调。</p>
     */
    private ArtifactOutcome generateArtifacts(Requirement requirement, Repo repo, CodeGenTask task,
                                              Long operatorId, String operatorName) {
        List<UserStory> stories = userStoryRepository.findByRequirementId(requirement.getId());
        if (stories == null || stories.isEmpty()) {
            // 这不是「模型没产出」，是流程没走到位。文案要指向用户该做的事，不是让他重试。
            throw BusinessException.conflict(
                    "本需求还没有确认的特性故事，无法生成代码。请先完成 ④ 特性故事拆分与确认再发起 ⑤。");
        }

        List<Map<String, Object>> modelFiles = new ArrayList<>();
        AiRunMeta lastMeta = null;
        for (UserStory story : stories) {
            // round 取任务的 retryRound：自闭环重试时模型要知道这是第几轮，产出才会变；
            // forceBlockFile=false 让模型正常产出而不是故意给坏文件。
            AiCallContext ctx = new AiCallContext(SkillStageEnum.CODE_GENERATE,
                    MergedStageEnum.CODE_GEN_REVIEW, requirement.getId(), null,
                    task.getRetryRound() == null ? 0 : task.getRetryRound(), task.getId());
            AiResult<List<Map<String, Object>>> result =
                    aiGateway.fileResults(ctx, requirement, story, MergedStageEnum.CODE_GEN_REVIEW,
                            ctx.round(), false);
            if (result == null || result.value() == null) {
                throw BusinessException.badRequest("模型没有返回代码文件（故事 " + story.getCode() + "）");
            }
            modelFiles.addAll(result.value());
            if (result.meta() != null) {
                lastMeta = result.meta();
            }
        }
        if (modelFiles.isEmpty()) {
            throw BusinessException.conflict(
                    "模型没有产出任何代码文件，本次提交无内容可提交（仓库未做任何改动）。");
        }

        Long skillRunId = lastMeta == null ? null : lastMeta.runId();
        List<GenArtifact> artifacts;
        try {
            artifacts = modelArtifactAdapter.adapt(modelFiles, skillRunId);
        } catch (ArtifactGateBlockedException e) {
            // 留痕与状态都要写（REQUIRES_NEW，不回滚），页面才说得出「发生了什么、原文在哪」。
            task.setSkillRunId(e.skillRunId() == null ? skillRunId : e.skillRunId());
            task.setErrorMessage(e.getMessage());
            // 明细单独落一列：errorMessage 只是一句汇总，用户在页面上要认出「改哪个文件」，
            // 靠的是 rawPath 与理由。这一列的写入在失败路径上，不是回查端点的一部分——
            // 回查端点仍然是纯读（不改状态、不写审计）。
            artifactRejectionService.record(task, e);
            task.setUpdatedAt(Instant.now());
            codeGenTaskRepository.save(task);
            auditLogService.logRequiresNew(requirement.getId(), operatorId, operatorName,
                    "CODEGEN_PATH_BLOCKED", CodeGenStatus.GENERATED.name(), CodeGenStatus.FAILED.name(),
                    Map.of("repoId", String.valueOf(repo.getId()),
                            "totalFiles", String.valueOf(e.totalFiles()),
                            "rejectedFiles", String.valueOf(e.rejected().size()),
                            "skillRunId", e.skillRunId() == null ? "" : String.valueOf(e.skillRunId()),
                            "reason", e.getMessage()));
            throw e;
        }

        // SkillMeta 取模型的真实身份：模型名来自 AiRunMeta（就是 skill_execution_log.model_name 的来源），
        // skill 名/版本来自模型侧装配信息。取不到时回落到阶段常量，但<b>绝不</b>再写 template-local——
        // 那会让提交 message 说一件不存在的事。
        String modelName = lastMeta == null || lastMeta.modelName() == null
                ? "unknown-model" : lastMeta.modelName();
        String skillName = lastMeta == null || lastMeta.skillCode() == null
                ? "code_generate" : lastMeta.skillCode();
        String skillVersion = lastMeta == null || lastMeta.skillVersion() == null
                ? "1.0.0" : lastMeta.skillVersion();
        return new ArtifactOutcome(artifacts,
                new CommitMessageMetaBuilder.SkillMeta(skillName, skillVersion, modelName), skillRunId);
    }

    /**
     * 生成结果与它的元数据。<b>两者必须一起传</b>：提交 message 里的模型名要来自同一次调用的
     * {@code AiRunMeta}，分两处各取一次就可能不一致。
     *
     * <p>{@code skillRunId} 同理由这里带出：它就是产出这批文件的生成调用的
     * {@code skill_execution_log.id}，前端据此回查本次的 aiMode / modelName。</p>
     */
    private record ArtifactOutcome(List<GenArtifact> artifacts,
                                   CommitMessageMetaBuilder.SkillMeta skillMeta,
                                   Long skillRunId) {
    }

    /**
     * 生成产物（文件路径 + 类名 + 内容 + 是否接口变更 + 变化类型）。
     *
     * <p>{@code changeType} 一律来自模型输出（{@code CREATE}/{@code MODIFY} 或 SKILL 的
     * {@code create}/{@code update}），缺失时才交给
     * {@link CommitFileActions#actionOfOrInfer} 按仓库索引推断，推断不出即阻断——
     * 模型确实可能不知道自己是在改还是在建。</p>
     *
     * <p><b>这里不再有「模板拼装」这条来源</b>：⑤ 的产物统一由
     * {@link ModelArtifactAdapter} 从模型输出转出来，路径由模型给出、内容逐字保留。</p>
     */
    record GenArtifact(String filePath, String className, String content, boolean apiChange,
                       String changeType) {
    }

    /**
     * 把产物接成待提交文件：<b>推不出变化类型就整批阻断</b>。
     *
     * <p><b>为什么是整批</b>：一次提交的原子单位是任务，不是文件。一个特性的
     * Service + Controller + 测试互相引用，提交一半必然编译不过；「部分成功」比
     * 「失败」更难让用户判断该做什么。所以这里一旦遇到推不出来的，<b>立刻抛</b>，
     * 而不是跳过它继续攒其余的文件。</p>
     *
     * <p><b>为什么文案要分情况</b>：三种「推不出来」对用户意味着完全不同的动作——
     * 缺索引要建索引；模型说要改但仓库没有，要核对产物；模型说新建但仓库已有，
     * 要把它改成「修改」。一句话笼统说「无法确定」等于把三条路都堵死。</p>
     *
     * @param artifacts    模型/模板产物
     * @param indexedPaths 仓库索引里的全部文件路径；{@code null} 表示索引不可用
     * @return 待提交文件（action 已确定）
     * @throws BusinessException 409，任一文件的变化类型无法确定
     */
    static List<CommitPublisher.FileBlob> toFileBlobs(List<GenArtifact> artifacts, Set<String> indexedPaths) {
        if (artifacts == null || artifacts.isEmpty()) {
            throw BusinessException.conflict("模型没有产出任何文件，本次提交无内容可提交");
        }
        boolean indexUsable = indexedPaths != null;
        List<CommitPublisher.FileBlob> blobs = new ArrayList<>(artifacts.size());
        for (GenArtifact a : artifacts) {
            String action = CommitFileActions.actionOfOrInfer(a.changeType(), a.filePath(), indexedPaths);
            if (action == null) {
                throw BusinessException.conflict(undeterminedReason(a, indexUsable));
            }
            blobs.add(new CommitPublisher.FileBlob(action, a.filePath(), a.content()));
        }
        return blobs;
    }

    /**
     * 待提交文件 → outbox 快照项。
     *
     * <p>内容哈希在这里算（{@code OutboxFile.of} 负责算），不另外维护一份——两份哈希口径
     * 稍有差别，恢复任务就比对不上，而那时现场已经过去了。</p>
     */
    private static List<PublishOutboxService.OutboxFile> toOutboxFiles(List<CommitPublisher.FileBlob> blobs) {
        return blobs.stream()
                .map(b -> PublishOutboxService.OutboxFile.of(b.filePath(), b.content(), b.action()))
                .toList();
    }

    /**
     * 提交失败分类，决定自动重试还是叫人来。
     *
     * <p>判据按错误性质而不是按异常类型：<b>5xx / 429 / 网络超时</b>是「这次没成，下次可能成」；
     * <b>401/403</b> 是凭据问题、<b>400/409</b> 是内容与仓库现状冲突——这些重试一百次也还是同一个结果，
     * 标成可重试只会让任务在队列里空转并把用户挡在「正在重试」后面。</p>
     */
    static OutboxState classifyPublishFailure(Throwable error) {
        Throwable cursor = error;
        while (cursor != null) {
            if (cursor instanceof BusinessException be) {
                int code = be.getCode();
                if (code >= 500 || code == 429) {
                    return OutboxState.FAILED_RETRYABLE;
                }
                if (code == 401 || code == 403 || code == 400 || code == 404 || code == 409) {
                    return OutboxState.FAILED_TERMINAL;
                }
            }
            cursor = cursor.getCause() == cursor ? null : cursor.getCause();
        }
        // 判断不了的一律当可重试：标终态会让用户以为「已经有人处理过了」。
        // 可重试有退避上限，最坏也就是放弃后留给人工，不会永远占着。
        return OutboxState.FAILED_RETRYABLE;
    }

    /** 把「推不出来」的三种成因写成用户看得懂、且指向不同动作的说明。 */
    private static String undeterminedReason(GenArtifact artifact, boolean indexUsable) {
        String path = artifact == null ? "" : artifact.filePath();
        String declared = artifact == null || artifact.changeType() == null
                ? null : artifact.changeType().trim().toUpperCase(Locale.ROOT);
        String head = "文件 " + path + " 的变化类型无法确定：";
        if (!indexUsable) {
            return head + "仓库索引不可用，无法判断该文件是否已存在。请先重建索引，再重新发起代码生成。";
        }
        if (declared == null || declared.isBlank()) {
            return head + "模型未声明是新建还是修改，且仓库索引中没有该路径。"
                    + "请先重建/同步仓库索引；若确认这是新文件，请让模型在产物中声明 changeType=CREATE。";
        }
        if ("MODIFY".equals(declared) || "MODIFIED".equals(declared) || "UPDATE".equals(declared)) {
            return head + "模型声明为「修改」（" + artifact.changeType() + "），但仓库索引中不存在该路径。"
                    + "请核对产物路径是否正确；若确实是新文件，应声明为 CREATE。";
        }
        if ("CREATE".equals(declared) || "ADDED".equals(declared) || "ADD".equals(declared)) {
            return head + "模型声明为「新建」（" + artifact.changeType() + "），但仓库索引中已存在该路径。"
                    + "应改为 MODIFY，否则上游会以「文件已存在」拒绝本次提交。";
        }
        return head + "模型的 changeType 无法识别（" + artifact.changeType() + "），且索引推断不出。";
    }

    /**
     * 取该仓库已索引的文件路径。
     *
     * <p><b>为什么现在就在事务外调用</b>：本方法（经 {@code run} → {@code runOne}）
     * 刻意不带 {@code @Transactional}（见 {@code run} 的 javadoc），所以这次查询
     * 天然是「事务外的只读查询」。Task 3 会把提交段进一步拆到 outbox，那时这一步仍然
     * 在事务外——提前按事务外写，避免到 Task 3 再返工。</p>
     *
     * <p><b>为什么索引不存在时返回空集而不是 null</b>：<b>仓库确实没索引</b>与
     * <b>索引不可用</b>是两件事。前者是「这个仓库一个文件都没索引到」——对模板产物来说
     * 是正常状态（演示数据就没建索引），此时缺失 changeType 应当阻断并提示「先建索引」，
     * 而不是让 {@code actionOfOrInfer} 拿到 null 走去另一套文案。两者都阻断，但提示不同。</p>
     */
    private Set<String> indexedPaths(Long repoId) {
        RepoMemoryIndex index = repoMemoryIndexRepository
                .findFirstByRepoIdOrderByCreatedAtDesc(repoId).orElse(null);
        return indexedPathsOf(index, repoMemoryChunkRepository.findByRepoId(repoId));
    }

    /**
     * 把「索引记录 + 片段」映射成 {@code actionOfOrInfer} 要的路径集，
     * <b>并把「索引不可用」表达成 {@code null}</b>。
     *
     * <p><b>为什么不能直接传 {@code findByRepoId} 的结果</b>：它对「从没建过索引」
     * 和「建过索引但仓库确实是空的」都返回空 {@code List}。两者都传空 {@code Set} 的话，
     * 没建索引的仓库里所有文件都会被判成「新建」而顺利通过——闸门看着在，一次都不会阻断。
     * 这正是 Chief 抓到的空转。</p>
     *
     * <p><b>为什么 {@code NOT_INDEXED} 连残留片段也忽略</b>：索引失败后库里可能留着半截片段，
     * 那种「看起来有数据、实际不完整」的索引比没有索引更会骗人——它会把一个
     * 真实存在的文件判成「不存在，可以新建」，然后被上游以「文件已存在」拒绝。</p>
     *
     * @param index  最近一次索引记录；{@code null} 表示该仓库从未建过索引
     * @param chunks 索引片段（可为 {@code null}）
     * @return 可用时返回真实路径集（可为空集）；不可用时返回 {@code null}
     */
    static Set<String> indexedPathsOf(RepoMemoryIndex index, List<RepoMemoryChunk> chunks) {
        if (index == null) {
            return null;
        }
        IndexStatus status = index.getStatus();
        if (status != IndexStatus.INDEXED && status != IndexStatus.INCREMENTAL) {
            return null;
        }
        if (chunks == null) {
            return new LinkedHashSet<>();
        }
        // 路径口径必须与提交层一致（反斜杠归一），否则模型给斜杠、索引存反斜杠时永远匹配不上，
        // 所有已存在文件都会被当成新建。
        return chunks.stream()
                .filter(chunk -> chunk != null && chunk.getFilePath() != null)
                .map(chunk -> chunk.getFilePath().replace('\\', '/'))
                .filter(path -> !path.isBlank())
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
    }

    /** MR 结果持有（解耦内部类型）。 */
    private record MrResult(String iid, String url) {
    }
}
