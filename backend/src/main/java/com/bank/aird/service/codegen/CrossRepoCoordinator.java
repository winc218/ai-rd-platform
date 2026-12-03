package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.CodeGenConcurrencyConfig;
import com.bank.aird.dto.codegen.CrossRepoSubmitResponse;
import com.bank.aird.dto.codegen.RepoDependencyCreateRequest;
import com.bank.aird.dto.codegen.RepoDependencyVO;
import com.bank.aird.dto.codegen.RepoReleaseGateVO;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoChangeDependency;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.DependencyType;
import com.bank.aird.enums.DepStatus;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RepoChangeDependencyRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.GitLabSyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 跨仓库变更协调器（对齐 07 §8 / §8.1 / §8.2 + PRD §4K、§4N.1、§4N.2）。
 *
 * <p>职责：
 * <ol>
 *   <li><b>统一提交组</b>：同一需求多仓库生成 {@code xrepoGroupId}，按组批量建分支/提交/建 MR
 *       （复用 T04 的 {@link PlatformGenCoordinator} / {@link LocalAgentGenCoordinator} 与
 *       {@link GitLabSyncService}）。</li>
 *   <li><b>MR 互带</b>：建 MR 时描述注入「本需求还涉及 XX 仓库，关联 MR：[占位]」；全部仓库 MR 建成后
 *       <b>第二次回填</b>关联 MR 列表（更新各 MR 描述）。</li>
 *   <li><b>变更依赖联动</b>：统一提交完成后更新 {@link RepoChangeDependency#getStatus()} = {@code SYNCED}。</li>
 *   <li><b>放行门槛</b>（PRD §4K.2 / §4N.1 #34=C / §4N.2 #59=A）：策略由
 *       {@code app.codegen.multi-repo-strategy} 控制，<b>{@code STRICT} 默认</b>（所有涉及仓库就绪才统一放行）/
 *       {@code INDEPENDENT}（各仓库独立）；<b>就绪定义见 {@link DeliveryBasisSelector}</b>——
 *       已核对提交 / 平台已建 MR / 模式B 回查通过，三者任一即可；需求级可覆盖；
 *       STRICT 下未全就绪 → 阻断并给出未就绪清单。</li>
 * </ol>
 *
 * <p><b>为什么就绪定义不在本类里写</b>：这一口径有两个使用方（本类与
 * {@code EvidenceFactsCollector}）。V52 之前两边各自写「按 id 取最新任务」，
 * 单产物时碰巧都对；多产物时会静默各取一个不同的人，门禁说就绪、证据挂别人 sha，
 * 且两处都不报错。口径收敛到 {@link DeliveryBasisSelector} 之后，
 * 「改判据」这件事只需要改一处，也只需要测一处。</p>
 *
 * <p><b>边界（T05）</b>：本类只做「就绪判定与阻断清单」，<b>不推进</b>需求进入 ⑦；
 * 牵头人 approve 认领卡点（{@code ClaimGate}）属 T08。需求状态在所有模式下仍停留 ⑤ {@code CODE_GEN_REVIEWING}。</p>
 */
@Service
public class CrossRepoCoordinator {

    private static final Logger log = LoggerFactory.getLogger(CrossRepoCoordinator.class);

    /** 严格模式：所有涉及仓库就绪才统一放行（#34=C 默认）。 */
    public static final String STRICT = "STRICT";
    /** 独立模式：各仓库独立进⑥（#34=C 可配）。 */
    public static final String INDEPENDENT = "INDEPENDENT";
    /** 统一提交组 id 前缀。 */
    public static final String GROUP_PREFIX = "XREQ-";

    private final RequirementRepository requirementRepository;
    private final ReqRepoLinkRepository reqRepoLinkRepository;
    private final RepoRepository repoRepository;
    private final RepoChangeDependencyRepository repoChangeDependencyRepository;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final CodeGenVerifyRecordRepository codeGenVerifyRecordRepository;
    private final PlatformGenCoordinator platformGenCoordinator;
    private final LocalAgentGenCoordinator localAgentGenCoordinator;
    private final GitLabSyncService gitLabSyncService;
    private final CodeGenConcurrencyConfig codeGenConcurrencyConfig;
    private final AuditLogService auditLogService;
    private final IdGenerator idGenerator;

    /** #59=A：严格全仓库认领后放行（预留，T08 使用；本批仅记录）。 */
    @Value("${app.codegen.claim-require-all-repos:true}")
    private boolean claimRequireAllRepos = true;

    /** 需求级策略覆盖（进程内；本批无 schema 变更，需求级配置 UI 属后续批次）。 */
    private final Map<Long, String> requirementStrategyOverride = new ConcurrentHashMap<>();

    public CrossRepoCoordinator(RequirementRepository requirementRepository,
                                ReqRepoLinkRepository reqRepoLinkRepository,
                                RepoRepository repoRepository,
                                RepoChangeDependencyRepository repoChangeDependencyRepository,
                                CodeGenTaskRepository codeGenTaskRepository,
                                CodeGenVerifyRecordRepository codeGenVerifyRecordRepository,
                                PlatformGenCoordinator platformGenCoordinator,
                                LocalAgentGenCoordinator localAgentGenCoordinator,
                                GitLabSyncService gitLabSyncService,
                                CodeGenConcurrencyConfig codeGenConcurrencyConfig,
                                AuditLogService auditLogService,
                                IdGenerator idGenerator) {
        this.requirementRepository = requirementRepository;
        this.reqRepoLinkRepository = reqRepoLinkRepository;
        this.repoRepository = repoRepository;
        this.repoChangeDependencyRepository = repoChangeDependencyRepository;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.codeGenVerifyRecordRepository = codeGenVerifyRecordRepository;
        this.platformGenCoordinator = platformGenCoordinator;
        this.localAgentGenCoordinator = localAgentGenCoordinator;
        this.gitLabSyncService = gitLabSyncService;
        this.codeGenConcurrencyConfig = codeGenConcurrencyConfig;
        this.auditLogService = auditLogService;
        this.idGenerator = idGenerator;
    }

    // ==================== 统一提交（接口 43） ====================

    /**
     * 同一需求跨仓库统一提交（对齐 07 §8.2）。
     *
     * <p>流程：解析涉及仓库 → 生成 {@code xrepoGroupId} → 按模式（A/B）批量建分支/提交/建 MR →
     * 依赖置 {@code SYNCED} → <b>MR 互带回填</b> → 放行门槛校验。</p>
     *
     * @param requirementId    需求 id
     * @param repoIds          涉及仓库（可空：由 {@code ReqRepoLink} 解析）
     * @param mode             生成模式（可空默认 {@code PLATFORM}）
     * @param strategyOverride 需求级策略覆盖（可空；{@code STRICT}/{@code INDEPENDENT}）
     */
    @Transactional
    public CrossRepoSubmitResponse submitCrossRepo(Long requirementId, List<Long> repoIds, CodeGenMode mode,
                                                   String strategyOverride, Long operatorId, String operatorName) {
        Requirement requirement = requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        List<Long> targets = resolveInvolvedRepoIds(requirementId, repoIds);
        if (targets.isEmpty()) {
            throw BusinessException.conflict("请先确认本需求涉及仓库（ReqRepoLink 为空，无法发起跨仓库统一提交）");
        }
        CodeGenMode resolvedMode = mode == null ? CodeGenMode.PLATFORM : mode;
        String strategy = resolveStrategy(requirementId, strategyOverride);
        // 同一需求统一提交组 id（多仓库一致，便于 MR 互带与聚合）
        String xrepoGroupId = GROUP_PREFIX + requirementId;

        List<CodeGenTask> tasks;
        if (resolvedMode == CodeGenMode.LOCAL) {
            tasks = localAgentGenCoordinator.start(requirementId, targets, operatorId, operatorName);
            tasks = stampGroupId(tasks, xrepoGroupId);
        } else {
            // 复用 T04 模式A 全链路（其内部已置 xrepoGroupId = XREQ-{requirementId}）
            tasks = platformGenCoordinator.run(requirementId, targets, operatorId, operatorName);
            tasks = stampGroupId(tasks, xrepoGroupId);
        }

        // 变更依赖联动：统一提交完成 → SYNCED
        int synced = markDependenciesSynced(requirementId);
        // MR 互带：第二次回填关联 MR 列表（模式A 才有平台侧 MR）
        int backfilled = backfillMrLinks(xrepoGroupId);
        // 放行门槛校验
        RepoReleaseGateVO gate = checkReleaseGate(requirementId, strategy);

        // stageFrom/stageTo 只放阶段枚举名或 null。这里原来是 xrepoGroupId（XREQ-<需求ID>），
        // 那是分组标识而不是阶段；组 id 放 detail，避免审计表出现 stage_to=XREQ-123 这种账
        // （这两列是 VARCHAR(32)，一旦 id 位数或前缀变化就会撞长度）。
        auditLogService.log(requirementId, operatorId, operatorName, "CODEGEN_CROSS_REPO_SUBMIT",
                null, null,
                Map.of("repoIds", targets, "mode", resolvedMode.name(), "strategy", strategy,
                        "taskCount", tasks.size(), "depsSynced", synced, "mrBackfilled", backfilled,
                        "xrepoGroupId", xrepoGroupId,
                        "gatePass", gate.pass()));

        List<CrossRepoSubmitResponse.RepoTaskItem> items = new ArrayList<>();
        for (CodeGenTask t : tasks) {
            Repo repo = t.getRepoId() == null ? null : repoRepository.findById(t.getRepoId()).orElse(null);
            items.add(new CrossRepoSubmitResponse.RepoTaskItem(
                    t.getId(), t.getRepoId(),
                    repo == null ? null : repo.getRepoKey(), repo == null ? null : repo.getName(),
                    t.getMode() == null ? null : t.getMode().name(),
                    t.getStatus() == null ? null : t.getStatus().name(),
                    t.getStatus() == null ? null : t.getStatus().getLabel(),
                    t.getBranchName(), t.getMrIid(), t.getMrUrl(), t.getCommitSha()));
        }
        return new CrossRepoSubmitResponse(requirementId, xrepoGroupId, strategy, items, gate);
    }

    /** 将任务打上统一提交组 id（幂等；仅对未设置/不一致者写库）。 */
    private List<CodeGenTask> stampGroupId(List<CodeGenTask> tasks, String xrepoGroupId) {
        List<CodeGenTask> result = new ArrayList<>();
        for (CodeGenTask t : tasks) {
            if (!xrepoGroupId.equals(t.getXrepoGroupId())) {
                t.setXrepoGroupId(xrepoGroupId);
                t.setUpdatedAt(Instant.now());
                t = codeGenTaskRepository.save(t);
            }
            result.add(t);
        }
        return result;
    }

    // ==================== 放行门槛（PRD §4K.2 / §4N.1 / §4N.2） ====================

    /** 放行门槛检查（默认策略）。 */
    public RepoReleaseGateVO checkReleaseGate(Long requirementId) {
        return checkReleaseGate(requirementId, null);
    }

    /**
     * 放行门槛检查。
     *
     * <p>{@code STRICT}：本需求<b>所有涉及仓库</b>任务就绪才放行，否则阻断并给出未就绪清单；
     * {@code INDEPENDENT}：各仓库独立，恒放行（仅返回明细）。</p>
     *
     * <p><b>就绪取自哪一份产物</b>：同一 (需求, 仓库) 可能有多份产物（代码产物按人隔离，V52）。
     * 这里<b>不限归属人</b>——门槛问的是「这个需求在这个仓库有没有可交付的改动」，
     * 不是「某个人的任务成没成」。多份并存时取依据最强的一份（见 {@link DeliveryBasisSelector}），
     * 并把总份数摊在 {@code artifactCount} 上，让人看得见「这个仓库不止一份产物」。</p>
     *
     * @param strategyOverride 需求级策略覆盖（可空）
     */
    public RepoReleaseGateVO checkReleaseGate(Long requirementId, String strategyOverride) {
        requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        List<Long> involved = resolveInvolvedRepoIds(requirementId, null);
        String strategy = resolveStrategy(requirementId, strategyOverride);
        List<CodeGenTask> tasks = codeGenTaskRepository.findByRequirementId(requirementId);

        // 一次取回查记录（每任务最新一条）。**必须批取**：逐任务查会在多仓库多产物时变成 N+1，
        // 而门槛是每次打开详情都会调的读路径。
        Map<Long, CodeGenVerifyRecord> latestRecordOf = DeliveryBasisSelector.latestByTask(
                tasks.isEmpty() ? List.of()
                        : codeGenVerifyRecordRepository.findByCodeGenTaskIdInOrderByVerifyTimeDesc(
                        tasks.stream().map(CodeGenTask::getId).filter(Objects::nonNull).toList()));

        List<RepoReleaseGateVO.RepoReadinessItem> details = new ArrayList<>();
        List<String> notReady = new ArrayList<>();
        int multiArtifactRepos = 0;
        for (Long repoId : involved) {
            Repo repo = repoRepository.findById(repoId).orElse(null);
            List<CodeGenTask> ofRepo = tasks.stream()
                    .filter(t -> t != null && Objects.equals(repoId, t.getRepoId()))
                    .toList();
            DeliveryBasisSelector.Pick pick = DeliveryBasisSelector.select(ofRepo, latestRecordOf);
            CodeGenTask task = pick.task();
            boolean ready = pick.basis().releasable();
            if (pick.alternativeCount() > 1) {
                multiArtifactRepos++;
            }
            details.add(new RepoReleaseGateVO.RepoReadinessItem(
                    repoId, repo == null ? null : repo.getRepoKey(), repo == null ? null : repo.getName(),
                    task == null || task.getMode() == null ? null : task.getMode().name(),
                    task == null || task.getStatus() == null ? null : task.getStatus().name(),
                    task == null || task.getStatus() == null ? "未发起" : task.getStatus().getLabel(),
                    ready,
                    pick.basis().name(),
                    pick.label(),
                    pick.alternativeCount()));
            if (!ready) {
                notReady.add(repo == null ? String.valueOf(repoId) : repo.getRepoKey());
            }
        }

        boolean pass;
        String message;
        if (INDEPENDENT.equals(strategy)) {
            pass = true;
            message = "独立模式（INDEPENDENT）：各仓库独立进⑥，不统一阻断";
        } else if (notReady.isEmpty()) {
            pass = true;
            message = "严格模式（STRICT）：全部 " + involved.size() + " 个涉及仓库均就绪，可统一放行";
        } else {
            pass = false;
            message = "严格模式（STRICT）阻断：以下仓库未就绪 " + notReady + "（" + READY_DEFINITION_TEXT + "）";
        }
        // 多份产物并存要如实说出来：否则「就绪」看起来像这个仓库只有一份产物、且它就成了。
        // 这句话只描述事实，不改判定——多份里最强的那份已核对，就够放行。
        if (multiArtifactRepos > 0) {
            message = message + "；其中 " + multiArtifactRepos + " 个仓库存在多份产物并存，"
                    + "结论取自依据最强的一份（明细见 artifactCount）";
        }
        return new RepoReleaseGateVO(pass, strategy, notReady, details, message);
    }

    /**
     * 门槛说明里复述的就绪定义，<b>必须与 {@link DeliveryBasisSelector.Basis#releasable()} 同义</b>。
     *
     * <p>把它抽成常量不是洁癖：这段话会出现在阻断提示里，人照着它去补动作。
     * 判据改了而文案没改，人就会去补一件已经不算数的事（或者以为某件事不算数而白白等着）。</p>
     */
    static final String READY_DEFINITION_TEXT =
            "就绪定义：人已提交且平台核对通过、平台已建 MR、或模式B 回查通过，三者任一";

    // ==================== MR 互带回填（07 §8.1 / §8.2） ====================

    /**
     * 全部仓库 MR 建成后，第二次回填各 MR 描述中的「关联 MR 列表」。
     *
     * <p>对齐 07 §8.2：「本需求涉及 XX 仓库，关联 MR: [A,B,C]」——首次建 MR 时描述仅含占位，
     * 待同组全部 MR 就绪后统一回填为真实列表。</p>
     *
     * @param xrepoGroupId 统一提交组 id
     * @return 已回填的 MR 数
     */
    @Transactional
    public int backfillMrLinks(String xrepoGroupId) {
        if (xrepoGroupId == null || xrepoGroupId.isBlank()) {
            return 0;
        }
        List<CodeGenTask> group = codeGenTaskRepository.findByXrepoGroupId(xrepoGroupId);
        List<CodeGenTask> withMr = group.stream()
                .filter(t -> t.getMrIid() != null && !t.getMrIid().isBlank())
                .toList();
        if (withMr.isEmpty()) {
            return 0;
        }
        // 关联 MR 行（按仓库业务键升序，稳定可比）
        List<String> mrLines = new ArrayList<>();
        for (CodeGenTask t : withMr) {
            Repo repo = t.getRepoId() == null ? null : repoRepository.findById(t.getRepoId()).orElse(null);
            String key = repo == null ? String.valueOf(t.getRepoId()) : repo.getRepoKey();
            mrLines.add("- @" + key + " MR !" + t.getMrIid()
                    + (t.getMrUrl() == null ? "" : "：" + t.getMrUrl()));
        }
        mrLines.sort(String::compareTo);

        int count = 0;
        for (CodeGenTask t : withMr) {
            String description = buildMrDescription(t, group, mrLines);
            gitLabSyncService.updateMergeRequestDescription(t.getRepoId(), t.getMrIid(), description);
            count++;
        }
        log.info("跨仓库统一提交组 {} 完成 MR 互带回填：{} 个 MR", xrepoGroupId, count);
        return count;
    }

    /** 重建 MR 描述（本需求涉及仓库 + 冲突预检 + 关联 MR 列表）。 */
    private String buildMrDescription(CodeGenTask task, List<CodeGenTask> group, List<String> mrLines) {
        StringBuilder sb = new StringBuilder();
        sb.append("## 本需求涉及仓库\n");
        for (CodeGenTask t : group) {
            Repo repo = t.getRepoId() == null ? null : repoRepository.findById(t.getRepoId()).orElse(null);
            if (repo != null) {
                sb.append("- ").append(repo.getRepoKey()).append("（").append(repo.getName()).append("）\n");
            }
        }
        sb.append("\n## 冲突预检结果\n```json\n")
                .append(task.getConflictReportJson() == null ? "{}" : task.getConflictReportJson())
                .append("\n```\n");
        sb.append("\n## 关联 MR\n跨仓库统一提交组：").append(task.getXrepoGroupId()).append("\n");
        for (String line : mrLines) {
            sb.append(line).append("\n");
        }
        sb.append("\n> 由平台模式A 自动生成；本描述已由跨仓库协调完成 MR 互带回填（第二次更新）。\n");
        return sb.toString();
    }

    // ==================== 变更依赖登记 / 联动（接口 40~42，PRD §4K.1） ====================

    /** 依赖列表（接口 40）。 */
    public List<RepoDependencyVO> listDependencies(Long requirementId) {
        requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        List<RepoDependencyVO> result = new ArrayList<>();
        for (RepoChangeDependency d : repoChangeDependencyRepository.findByRequirementId(requirementId)) {
            result.add(toVO(d));
        }
        return result;
    }

    /** 新增跨仓库变更依赖（接口 41）。 */
    @Transactional
    public RepoDependencyVO addDependency(Long requirementId, RepoDependencyCreateRequest req, Long operatorId) {
        requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        if (req == null || req.fromRepoId() == null || req.toRepoId() == null) {
            throw new BusinessException(400, "fromRepoId 与 toRepoId 必填");
        }
        if (req.fromRepoId().equals(req.toRepoId())) {
            throw new BusinessException(400, "fromRepoId 与 toRepoId 不能相同");
        }
        repoRepository.findById(req.fromRepoId())
                .orElseThrow(() -> BusinessException.notFound("来源仓库不存在: " + req.fromRepoId()));
        repoRepository.findById(req.toRepoId())
                .orElseThrow(() -> BusinessException.notFound("目标仓库不存在: " + req.toRepoId()));

        RepoChangeDependency d = new RepoChangeDependency();
        d.setId(idGenerator.nextId());
        d.setRequirementId(requirementId);
        d.setFromRepoId(req.fromRepoId());
        d.setToRepoId(req.toRepoId());
        d.setType(req.type() == null ? DependencyType.API_CONTRACT : req.type());
        d.setDescription(req.description());
        d.setContractRef(req.contractRef());
        d.setStatus(DepStatus.PENDING);
        d.setOperatorId(operatorId);
        d.setCreatedAt(Instant.now());
        d.setUpdatedAt(Instant.now());
        RepoChangeDependency saved = repoChangeDependencyRepository.save(d);
        auditLogService.log(requirementId, operatorId, null, "REPO_DEPENDENCY_CREATED",
                null, saved.getStatus().name(),
                Map.of("fromRepoId", saved.getFromRepoId(), "toRepoId", saved.getToRepoId(),
                        "type", saved.getType().name()));
        return toVO(saved);
    }

    /** 更新依赖状态（接口 42）。 */
    @Transactional
    public RepoDependencyVO updateDependencyStatus(Long dependencyId, DepStatus status, Long operatorId) {
        if (status == null) {
            throw new BusinessException(400, "状态不能为空");
        }
        RepoChangeDependency d = repoChangeDependencyRepository.findById(dependencyId)
                .orElseThrow(() -> BusinessException.notFound("跨仓库依赖不存在: " + dependencyId));
        String from = d.getStatus() == null ? null : d.getStatus().name();
        d.setStatus(status);
        d.setUpdatedAt(Instant.now());
        RepoChangeDependency saved = repoChangeDependencyRepository.save(d);
        auditLogService.log(d.getRequirementId(), operatorId, null, "REPO_DEPENDENCY_STATUS",
                from, status.name(), Map.of("dependencyId", dependencyId));
        return toVO(saved);
    }

    /** 统一提交完成 → 本需求全部依赖置 {@code SYNCED}（07 §8.2）。 */
    private int markDependenciesSynced(Long requirementId) {
        int count = 0;
        for (RepoChangeDependency d : repoChangeDependencyRepository.findByRequirementId(requirementId)) {
            if (d.getStatus() != DepStatus.SYNCED) {
                d.setStatus(DepStatus.SYNCED);
                d.setUpdatedAt(Instant.now());
                repoChangeDependencyRepository.save(d);
                count++;
            }
        }
        return count;
    }

    // ==================== 内部 ====================

    private String resolveStrategy(Long requirementId, String strategyOverride) {
        if (strategyOverride != null && !strategyOverride.isBlank()) {
            String normalized = normalizeStrategy(strategyOverride);
            requirementStrategyOverride.put(requirementId, normalized);
            return normalized;
        }
        String override = requirementStrategyOverride.get(requirementId);
        if (override != null) {
            return override;
        }
        return normalizeStrategy(codeGenConcurrencyConfig.getMultiRepoSubmitStrategy());
    }

    private String normalizeStrategy(String raw) {
        if (raw == null) {
            return STRICT;
        }
        String v = raw.trim().toUpperCase(Locale.ROOT);
        return INDEPENDENT.equals(v) ? INDEPENDENT : STRICT;
    }

    /** 解析本需求涉及仓库（入参优先；否则从 {@code ReqRepoLink} 取）。 */
    private List<Long> resolveInvolvedRepoIds(Long requirementId, List<Long> repoIds) {
        if (repoIds != null && !repoIds.isEmpty()) {
            return new ArrayList<>(new java.util.LinkedHashSet<>(repoIds));
        }
        List<Long> fromLinks = new ArrayList<>();
        for (ReqRepoLink link : reqRepoLinkRepository.findByRequirementId(requirementId)) {
            fromLinks.add(link.getRepoId());
        }
        return fromLinks;
    }

    private RepoDependencyVO toVO(RepoChangeDependency d) {
        Repo from = repoRepository.findById(d.getFromRepoId()).orElse(null);
        Repo to = repoRepository.findById(d.getToRepoId()).orElse(null);
        return RepoDependencyVO.of(d,
                from == null ? null : from.getRepoKey(), from == null ? null : from.getName(),
                to == null ? null : to.getRepoKey(), to == null ? null : to.getName());
    }

    /** 是否严格模式（运维/测试断言用）。 */
    public boolean isStrictMode() {
        return STRICT.equals(normalizeStrategy(codeGenConcurrencyConfig.getMultiRepoSubmitStrategy()));
    }

    /** 是否要求全仓库认领后放行（#59=A，预留 T08）。 */
    public boolean isClaimRequireAllRepos() {
        return claimRequireAllRepos;
    }

    /** 需求级策略覆盖（测试/后续需求级配置接入用）。 */
    public void overrideRequirementStrategy(Long requirementId, String strategy) {
        requirementStrategyOverride.put(requirementId, normalizeStrategy(strategy));
    }
}
