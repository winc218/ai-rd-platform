package com.bank.aird.service.repo;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.config.RepoRetrievalConfig;
import com.bank.aird.dto.repo.InferResultVO;
import com.bank.aird.dto.repo.RepoLinkVO;
import com.bank.aird.dto.repo.RepoScopeVO;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoModule;
import com.bank.aird.entity.RepoProfile;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StoryRepoLink;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.repository.RepoModuleRepository;
import com.bank.aird.repository.RepoProfileRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StoryRepoLinkRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 需求/故事 ↔ 仓库范围解析器（AI 推测 + 人工指定 + 留痕，决策5/8，对齐 07 §2.2.5 / §6.3 / PRD §4H）。
 *
 * <p>推测依据为**已确认的仓库档案**（{@link RepoProfile}，humanConfirmed=true）与模块清单；
 * 命中方式为**关键词 + 模块路径匹配**（#36 无 embedding 的降级主路径）；置信度 &lt; 阈值（默认 0.5）
 * 仅作建议、不落库（#40）。推测结果必须可解释（reason + confidence + matchedModules）。</p>
 */
@Service
public class RepoScopeResolver {

    private final RequirementRepository requirementRepository;
    private final UserStoryRepository userStoryRepository;
    private final RepoRepository repoRepository;
    private final RepoModuleRepository repoModuleRepository;
    private final RepoProfileRepository repoProfileRepository;
    private final ReqRepoLinkRepository reqRepoLinkRepository;
    private final StoryRepoLinkRepository storyRepoLinkRepository;
    private final RepoService repoService;
    private final RepoRetrievalConfig retrievalConfig;
    private final AuditLogService auditLogService;
    private final UserService userService;
    private final com.bank.aird.service.parse.AiStructuredOutputService aiStructuredOutputService;
    private final IdGenerator idGenerator;

    public RepoScopeResolver(RequirementRepository requirementRepository,
                             UserStoryRepository userStoryRepository,
                             RepoRepository repoRepository,
                             RepoModuleRepository repoModuleRepository,
                             RepoProfileRepository repoProfileRepository,
                             ReqRepoLinkRepository reqRepoLinkRepository,
                             StoryRepoLinkRepository storyRepoLinkRepository,
                             RepoService repoService,
                             RepoRetrievalConfig retrievalConfig,
                             AuditLogService auditLogService,
                             UserService userService,
                             com.bank.aird.service.parse.AiStructuredOutputService aiStructuredOutputService,
                             IdGenerator idGenerator) {
        this.requirementRepository = requirementRepository;
        this.userStoryRepository = userStoryRepository;
        this.repoRepository = repoRepository;
        this.repoModuleRepository = repoModuleRepository;
        this.repoProfileRepository = repoProfileRepository;
        this.reqRepoLinkRepository = reqRepoLinkRepository;
        this.storyRepoLinkRepository = storyRepoLinkRepository;
        this.repoService = repoService;
        this.retrievalConfig = retrievalConfig;
        this.auditLogService = auditLogService;
        this.userService = userService;
        this.aiStructuredOutputService = aiStructuredOutputService;
        this.idGenerator = idGenerator;
    }

    // ---------- AI 推测：需求级（粗定） ----------

    @Transactional
    public InferResultVO inferForRequirement(Long requirementId, Long operatorId) {
        Requirement req = requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));
        Set<String> src = grams(req.getTitle() + " " + (req.getContentText() == null ? "" : req.getContentText()));

        List<RepoLinkVO> persisted = new ArrayList<>();
        List<RepoLinkVO> suggestions = new ArrayList<>();
        int candidateCount = 0;

        for (Repo repo : confirmedCandidateRepos()) {
            candidateCount++;
            RepoProfile profile = repoProfileRepository
                    .findFirstByRepoIdAndHumanConfirmedTrueOrderByVersionDesc(repo.getId()).orElse(null);
            List<RepoModule> modules = repoModuleRepository.findByRepoIdOrderBySortAsc(repo.getId());
            Set<String> hay = repoHaystack(profile, modules);
            BigDecimal confidence = score(src, hay);
            if (confidence.signum() <= 0) {
                continue;
            }
            String matchedModulesJson = JsonUtil.toJson(matchedModules(src, modules));
            if (confidence.compareTo(retrievalConfig.getConfidenceThreshold()) >= 0) {
                ReqRepoLink link = upsertAiReqLink(requirementId, repo.getId(), confidence,
                        matchedModulesJson, src, operatorId);
                persisted.add(toReqLinkVO(link));
            } else {
                suggestions.add(suggestReqLinkVO(repo, confidence, matchedModulesJson, src));
            }
        }
        return parseInferResult(requirementId, new InferResultVO(requirementId, null, persisted, suggestions,
                candidateCount, retrievalConfig.getConfidenceThreshold()));
    }

    // ---------- AI 推测：故事级（精调，精确到模块） ----------

    @Transactional
    public InferResultVO inferForStory(Long userStoryId, Long operatorId) {
        UserStory story = userStoryRepository.findById(userStoryId)
                .orElseThrow(() -> BusinessException.notFound("用户故事不存在: " + userStoryId));
        Set<String> src = grams(story.getTitle() + " " + (story.getDescription() == null ? "" : story.getDescription()));

        List<RepoLinkVO> persisted = new ArrayList<>();
        List<RepoLinkVO> suggestions = new ArrayList<>();
        int candidateCount = 0;

        for (Repo repo : confirmedCandidateRepos()) {
            candidateCount++;
            RepoProfile profile = repoProfileRepository
                    .findFirstByRepoIdAndHumanConfirmedTrueOrderByVersionDesc(repo.getId()).orElse(null);
            List<RepoModule> modules = repoModuleRepository.findByRepoIdOrderBySortAsc(repo.getId());
            Set<String> hay = repoHaystack(profile, modules);
            BigDecimal confidence = score(src, hay);
            if (confidence.signum() <= 0) {
                continue;
            }
            List<Map<String, Object>> matched = matchedModules(src, modules);
            String bestModulePath = matched.isEmpty() ? null : String.valueOf(matched.get(0).get("modulePath"));
            if (confidence.compareTo(retrievalConfig.getConfidenceThreshold()) >= 0) {
                StoryRepoLink link = upsertAiStoryLink(userStoryId, repo.getId(), bestModulePath,
                        confidence, src, operatorId);
                persisted.add(toStoryLinkVO(link));
            } else {
                suggestions.add(suggestStoryLinkVO(repo, bestModulePath, confidence, src));
            }
        }
        return parseInferResult(null, new InferResultVO(null, userStoryId, persisted, suggestions,
                candidateCount, retrievalConfig.getConfidenceThreshold()));
    }

    /**
     * #5 多级容错解析链接入（07 §26.6 仓库/模块推测）：AI 推测结果的关键结构化字段
     * （{@code matchedModules[]} / {@code confidence}）经 L1~L5 提取并记录解析质量。
     *
     * <p>仅对「关键字段投影」执行容错解析（避免 VO 内 {@code Instant} 等非业务字段参与），
     * 推测结果仍以原对象为准；失败 → 仅建议不落库的既有规则（#40）不变。</p>
     */
    private InferResultVO parseInferResult(Long requirementId, InferResultVO result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("candidateCount", result.candidateCount());
        payload.put("threshold", result.threshold());
        payload.put("persisted", moduleHits(result.persisted()));
        payload.put("suggestions", moduleHits(result.suggestions()));
        String raw = JsonUtil.toJson(payload);
        // 仓库范围推测本轮仍是本地启发式（未纳入 v1.2 第一批真实阶段），因此模型名如实标
        // "heuristic-local" 而不是 "mock-model" —— 前者说的是"本地规则算的"，不冒充 AI 产物。
        aiStructuredOutputService.parseStage(
                com.bank.aird.service.parse.AiStructuredOutputService.STAGE_REPO_SCOPE,
                requirementId, "heuristic-local", raw, Map.class);
        return result;
    }

    /** 推测关键字段投影（命中模块 + 置信度）。 */
    private List<Map<String, Object>> moduleHits(List<RepoLinkVO> links) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (links == null) {
            return out;
        }
        for (RepoLinkVO v : links) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("repoId", v.repoId());
            m.put("confidence", v.confidence());
            m.put("matchedModulesJson", v.matchedModulesJson());
            out.add(m);
        }
        return out;
    }

    // ---------- 人工指定 ----------

    @Transactional
    public ReqRepoLink addManualReqLink(Long requirementId, Long repoId, String reason, Long operatorId) {
        requireRequirement(requirementId);
        repoService.getOrThrow(repoId);
        ReqRepoLink link = reqRepoLinkRepository.findByRequirementIdAndRepoId(requirementId, repoId)
                .orElseGet(() -> {
                    ReqRepoLink l = new ReqRepoLink();
                    l.setId(idGenerator.nextId());
                    l.setRequirementId(requirementId);
                    l.setRepoId(repoId);
                    l.setCreatedAt(Instant.now());
                    return l;
                });
        link.setSource(LinkSource.MANUAL);
        link.setReason(reason == null ? "人工指定" : reason);
        link.setHumanOverridden(true);
        link.setCreatedBy(operatorId);
        link.setUpdatedAt(Instant.now());
        ReqRepoLink saved = reqRepoLinkRepository.save(link);
        // v1.1 B1：人工指定即视为确认，必须落 REPO_LINK_CONFIRM 真实留痕（与 confirmLinks 同一动作、
        // detail 不同），前端「已自动确认（人工指定即视为确认）」的时间/操作人由此而来。
        long linkCount = reqRepoLinkRepository.countByRequirementId(requirementId);
        auditLogService.log(requirementId, operatorId, userService.nameOf(operatorId),
                REPO_LINK_CONFIRM_ACTION, null, null,
                Map.of("source", "MANUAL", "repoId", repoId, "linkCount", linkCount));
        return saved;
    }

    @Transactional
    public StoryRepoLink addManualStoryLink(Long userStoryId, Long repoId, String modulePath,
                                            String reason, Long operatorId) {
        requireStory(userStoryId);
        repoService.getOrThrow(repoId);
        StoryRepoLink link = findStoryLink(userStoryId, repoId, modulePath).orElseGet(() -> {
            StoryRepoLink l = new StoryRepoLink();
            l.setId(idGenerator.nextId());
            l.setUserStoryId(userStoryId);
            l.setRepoId(repoId);
            l.setModulePath(modulePath);
            l.setCreatedAt(Instant.now());
            return l;
        });
        link.setSource(LinkSource.MANUAL);
        link.setReason(reason == null ? "人工指定" : reason);
        link.setHumanOverridden(true);
        link.setCreatedBy(operatorId);
        link.setUpdatedAt(Instant.now());
        return storyRepoLinkRepository.save(link);
    }

    /** 人工覆盖 AI 建议（保留 aiSuggestedRepoJson 留痕）。 */
    @Transactional
    public RepoLinkVO overrideLink(Long linkId, Long repoId, String modulePath, Long operatorId) {
        repoService.getOrThrow(repoId);
        Optional<ReqRepoLink> reqLink = reqRepoLinkRepository.findById(linkId);
        if (reqLink.isPresent()) {
            ReqRepoLink link = reqLink.get();
            if (!Boolean.TRUE.equals(link.getHumanOverridden())) {
                link.setAiSuggestedRepoJson(snapshot(link.getRepoId(), link.getSource(), link.getReason()));
            }
            link.setRepoId(repoId);
            link.setSource(LinkSource.MANUAL);
            link.setReason("人工覆盖 AI 建议");
            link.setHumanOverridden(true);
            link.setCreatedBy(operatorId);
            link.setUpdatedAt(Instant.now());
            return toReqLinkVO(reqRepoLinkRepository.save(link));
        }
        Optional<StoryRepoLink> storyLink = storyRepoLinkRepository.findById(linkId);
        if (storyLink.isPresent()) {
            StoryRepoLink link = storyLink.get();
            if (!Boolean.TRUE.equals(link.getHumanOverridden())) {
                link.setAiSuggestedRepoJson(snapshot(link.getRepoId(), link.getSource(), link.getReason()));
            }
            link.setRepoId(repoId);
            if (modulePath != null) link.setModulePath(modulePath);
            link.setSource(LinkSource.MANUAL);
            link.setReason("人工覆盖 AI 建议");
            link.setHumanOverridden(true);
            link.setCreatedBy(operatorId);
            link.setUpdatedAt(Instant.now());
            return toStoryLinkVO(storyRepoLinkRepository.save(link));
        }
        throw BusinessException.notFound("关联记录不存在: " + linkId);
    }

    // ---------- 移除 ----------

    @Transactional
    public void removeReqLink(Long requirementId, Long linkId) {
        ReqRepoLink link = reqRepoLinkRepository.findByIdAndRequirementId(linkId, requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求仓库关联不存在: " + linkId));
        reqRepoLinkRepository.delete(link);
    }

    @Transactional
    public void removeStoryLink(Long userStoryId, Long linkId) {
        StoryRepoLink link = storyRepoLinkRepository.findByIdAndUserStoryId(linkId, userStoryId)
                .orElseThrow(() -> BusinessException.notFound("故事仓库关联不存在: " + linkId));
        storyRepoLinkRepository.delete(link);
    }

    // ---------- 查询 / 卡点 ----------

    public List<RepoLinkVO> listReqLinks(Long requirementId) {
        return reqRepoLinkRepository.findByRequirementId(requirementId).stream()
                .map(this::toReqLinkVO).toList();
    }

    public List<RepoLinkVO> listStoryLinks(Long userStoryId) {
        return storyRepoLinkRepository.findByUserStoryId(userStoryId).stream()
                .map(this::toStoryLinkVO).toList();
    }

    /** AI 建议 vs 人工修正留痕（优化燃料，对齐 PRD §4H.4）。 */
    public List<Map<String, Object>> auditReqLinks(Long requirementId) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ReqRepoLink link : reqRepoLinkRepository.findByRequirementId(requirementId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("linkId", link.getId());
            m.put("repoId", link.getRepoId());
            m.put("repoName", repoName(link.getRepoId()));
            m.put("source", link.getSource() == null ? null : link.getSource().name());
            m.put("humanOverridden", link.getHumanOverridden());
            m.put("reason", link.getReason());
            m.put("confidence", link.getConfidence());
            m.put("aiSuggestedRepoJson", link.getAiSuggestedRepoJson());
            m.put("createdByName", userService.nameOf(link.getCreatedBy()));
            m.put("updatedAt", link.getUpdatedAt());
            rows.add(m);
        }
        return rows;
    }

    /** 需求是否已关联仓库（⑤ 前置门禁）。 */
    public boolean hasLinks(Long requirementId) {
        return reqRepoLinkRepository.countByRequirementId(requirementId) > 0;
    }

    /** ⑤ 前置门禁强校验：ReqRepoLink 非空才允许进入⑤（#46）。 */
    public void assertReadyForCodeGen(Long requirementId) {
        if (!hasLinks(requirementId)) {
            throw BusinessException.conflict("请先确认本需求涉及仓库（ReqRepoLink 为空，阻断进入代码生成阶段⑤）");
        }
    }

    /** 「确认需求涉及仓库」审计动作名（{@link #confirmLinks} 写入，作为已确认标记）。 */
    public static final String REPO_LINK_CONFIRM_ACTION = "REPO_LINK_CONFIRM";

    /**
     * ④ 确认前门禁判定结果。
     *
     * @param linkCount          当前需求级关联条数（{@code req_repo_link} 行数）
     * @param manuallyConfirmed  是否已人工确认（口径见 {@link #inspectRepoScope}）
     * @param confirmed          门禁是否放行（{@code linkCount > 0 && manuallyConfirmed}）
     * @param confirmedAt        最近一条 {@code REPO_LINK_CONFIRM} 审计的落库时间（无记录 = null）
     * @param confirmedByName    最近一条 {@code REPO_LINK_CONFIRM} 审计的操作人（无记录 = null）
     */
    public record RepoScopeGate(long linkCount, boolean manuallyConfirmed, boolean confirmed,
                                Instant confirmedAt, String confirmedByName) {
    }

    /**
     * ④ 确认前门禁口径（「本需求涉及仓库是否已确认」）。
     *
     * <p><b>判断口径（无 confirmed 字段时的降级判定）</b>：{@link ReqRepoLink} 实体与
     * {@code req_repo_link} 表<b>没有</b> confirmed 列，{@link #confirmLinks} 的确认动作只写
     * {@code audit_log(action=REPO_LINK_CONFIRM)} 留痕。故「已人工确认」按下述任一条件成立判定：</p>
     * <ol>
     *   <li>{@code req_repo_link.source = MANUAL}（人工指定 / AI 建议被人工覆盖）；</li>
     *   <li>{@code req_repo_link.human_overridden = TRUE}（人工改过，留痕标记）；</li>
     *   <li>该需求存在 {@code REPO_LINK_CONFIRM} 审计记录（前端「仓库与交付设定 → 确认交付设定」
     *       会调用 {@code POST /requirements/{id}/repo-links/confirm} 写该留痕）。</li>
     * </ol>
     *
     * <p>只取 AI 推测且未人工确认的关联<b>不放行</b>，避免「AI 猜了几个仓库」被当作人工确认。</p>
     */
    public RepoScopeGate inspectRepoScope(Long requirementId) {
        List<ReqRepoLink> links = reqRepoLinkRepository.findByRequirementId(requirementId);
        if (links.isEmpty()) {
            return new RepoScopeGate(0, false, false, null, null);
        }
        boolean manual = links.stream().anyMatch(l -> l.getSource() == LinkSource.MANUAL
                || Boolean.TRUE.equals(l.getHumanOverridden()));
        // 只查「最近一条 REPO_LINK_CONFIRM 留痕」：既判「是否已确认」，也取 B1 要展示的时间/操作人；
        // 不拉全量审计行（门禁现在也会在阻断放行时执行）。
        AuditLog confirmLog = auditLogService.latestAction(requirementId, REPO_LINK_CONFIRM_ACTION);
        boolean confirmed = manual || confirmLog != null;
        return new RepoScopeGate(links.size(), confirmed, confirmed,
                confirmLog == null ? null : confirmLog.getCreatedAt(),
                confirmLog == null ? null : confirmLog.getActorName());
    }

    /** ④ 门禁状态只读视图（给前端 4 处展示统一读取；需求不存在 → 404）。 */
    public RepoScopeVO scopeOf(Long requirementId) {
        requireRequirement(requirementId);
        RepoScopeGate gate = inspectRepoScope(requirementId);
        return new RepoScopeVO(requirementId, gate.linkCount(), gate.manuallyConfirmed(), gate.confirmed(),
                gate.confirmedAt(), gate.confirmedByName());
    }

    /**
     * ④ 门禁通用强校验（④ 确认 / 阻断放行 / ⑫⑬ 退回重跑共用同一判据，409 文案中性化）。
     *
     * <p>必须在任何 {@code stateMachine.transition} 与业务写库之前调用（见 AGENTS.md 铁律 5）：
     * 抛异常时调用方事务回滚，需求状态不推进、阻断记录仍为待处置态，用户补齐仓库后可原地重试。</p>
     *
     * @param operation 触发门禁的业务动作（写进文案，如「确认特性与故事」「阻断放行」）
     */
    public void assertRepoScopeConfirmed(Long requirementId, String operation) {
        RepoScopeGate gate = inspectRepoScope(requirementId);
        if (gate.confirmed()) {
            return;
        }
        if (gate.linkCount() == 0) {
            throw BusinessException.conflict("「" + operation + "」前请先在「仓库与交付设定」关联本需求涉及仓库"
                    + "（当前 0 个仓库）。");
        }
        throw BusinessException.conflict("本需求涉及仓库待确认（当前关联 " + gate.linkCount()
                + " 个仓库）。判断口径：至少 1 个手工指定的仓库，或已执行「确认交付设定」。");
    }

    /**
     * ④ 特性与故事确认前的门禁强校验：本需求涉及仓库未确认时<b>直接阻断</b>（409）。
     *
     * <p>作为「④ 确认」事务的入口校验（{@code StageConfirmService.confirm} 在
     * {@code stateMachine.transition} 之前调用），因此抛异常时需求仍停留在
     * ④ 待确认态、可重试，⑤⑥⑦ 自闭环不会产生任何产物。</p>
     */
    public void assertRepoScopeConfirmedBeforeFeatureConfirm(Long requirementId) {
        // 保留原签名，内部委派通用门禁（既有调用点与测试零改动）
        assertRepoScopeConfirmed(requirementId, "确认特性与故事");
    }

    /**
     * 确认需求涉及仓库（人工卡点，权限点 {@code repo:link-confirm}，PRD §4H.5 / #47）。
     *
     * <p>确认前强制校验 {@code ReqRepoLink} 非空；确认动作写审计留痕。</p>
     *
     * @return 关联仓库数量
     */
    @Transactional
    public int confirmLinks(Long requirementId, Long operatorId, String operatorName) {
        requireRequirement(requirementId);
        long count = reqRepoLinkRepository.countByRequirementId(requirementId);
        if (count == 0) {
            throw BusinessException.conflict("请先确认本需求涉及仓库（ReqRepoLink 为空，阻断进入代码生成阶段⑤）");
        }
        auditLogService.log(requirementId, operatorId, operatorName, "REPO_LINK_CONFIRM",
                null, null, Map.of("linkCount", count));
        return (int) count;
    }

    // ---------- 视图装配 ----------

    public RepoLinkVO toReqLinkVO(ReqRepoLink l) {
        return new RepoLinkVO(l.getId(), l.getRequirementId(), null, l.getRepoId(),
                repoName(l.getRepoId()), repoKey(l.getRepoId()), null,
                l.getSource() == null ? null : l.getSource().name(),
                l.getSource() == null ? null : l.getSource().getLabel(),
                l.getReason(), l.getConfidence(), l.getMatchedModulesJson(), l.getHumanOverridden(),
                l.getAiSuggestedRepoJson(), userService.nameOf(l.getCreatedBy()),
                l.getCreatedAt(), l.getUpdatedAt());
    }

    public RepoLinkVO toStoryLinkVO(StoryRepoLink l) {
        return new RepoLinkVO(l.getId(), null, l.getUserStoryId(), l.getRepoId(),
                repoName(l.getRepoId()), repoKey(l.getRepoId()), l.getModulePath(),
                l.getSource() == null ? null : l.getSource().name(),
                l.getSource() == null ? null : l.getSource().getLabel(),
                l.getReason(), l.getConfidence(), null, l.getHumanOverridden(),
                l.getAiSuggestedRepoJson(), userService.nameOf(l.getCreatedBy()),
                l.getCreatedAt(), l.getUpdatedAt());
    }

    // ---------- 内部：推测与持久化 ----------

    private ReqRepoLink upsertAiReqLink(Long requirementId, Long repoId, BigDecimal confidence,
                                        String matchedModulesJson, Set<String> src, Long operatorId) {
        ReqRepoLink link = reqRepoLinkRepository.findByRequirementIdAndRepoId(requirementId, repoId)
                .orElseGet(() -> {
                    ReqRepoLink l = new ReqRepoLink();
                    l.setId(idGenerator.nextId());
                    l.setRequirementId(requirementId);
                    l.setRepoId(repoId);
                    l.setCreatedAt(Instant.now());
                    return l;
                });
        if (!Boolean.TRUE.equals(link.getHumanOverridden())) {
            link.setSource(LinkSource.AI);
            link.setConfidence(confidence);
            link.setMatchedModulesJson(matchedModulesJson);
            link.setReason("AI 推测：" + reason(src));
            link.setCreatedBy(operatorId);
            link.setUpdatedAt(Instant.now());
            return reqRepoLinkRepository.save(link);
        }
        return link;
    }

    private StoryRepoLink upsertAiStoryLink(Long userStoryId, Long repoId, String modulePath,
                                            BigDecimal confidence, Set<String> src, Long operatorId) {
        StoryRepoLink link = findStoryLink(userStoryId, repoId, modulePath).orElseGet(() -> {
            StoryRepoLink l = new StoryRepoLink();
            l.setId(idGenerator.nextId());
            l.setUserStoryId(userStoryId);
            l.setRepoId(repoId);
            l.setModulePath(modulePath);
            l.setCreatedAt(Instant.now());
            return l;
        });
        if (!Boolean.TRUE.equals(link.getHumanOverridden())) {
            link.setSource(LinkSource.AI);
            link.setConfidence(confidence);
            link.setReason("AI 推测：" + reason(src));
            link.setCreatedBy(operatorId);
            link.setUpdatedAt(Instant.now());
            return storyRepoLinkRepository.save(link);
        }
        return link;
    }

    private Optional<StoryRepoLink> findStoryLink(Long userStoryId, Long repoId, String modulePath) {
        return storyRepoLinkRepository.findByUserStoryId(userStoryId).stream()
                .filter(l -> l.getRepoId().equals(repoId))
                .filter(l -> modulePath == null ? l.getModulePath() == null : modulePath.equals(l.getModulePath()))
                .findFirst();
    }

    /** 已确认档案的候选仓库（仅 ACTIVE 且 humanConfirmed=true）。 */
    private List<Repo> confirmedCandidateRepos() {
        List<Repo> result = new ArrayList<>();
        for (RepoProfile profile : repoProfileRepository.findAll()) {
            if (!Boolean.TRUE.equals(profile.getHumanConfirmed())) {
                continue;
            }
            repoRepository.findById(profile.getRepoId())
                    .filter(r -> r.getStatus() == com.bank.aird.enums.RepoStatus.ACTIVE)
                    .ifPresent(r -> {
                        if (result.stream().noneMatch(x -> x.getId().equals(r.getId()))) {
                            result.add(r);
                        }
                    });
        }
        return result;
    }

    private Set<String> repoHaystack(RepoProfile profile, List<RepoModule> modules) {
        Set<String> hay = new HashSet<>();
        if (profile != null) {
            hay.addAll(grams(profile.getResponsibility()));
            hay.addAll(grams(profile.getTechStack()));
            hay.addAll(grams(profile.getModuleSummaryJson()));
        }
        for (RepoModule m : modules) {
            hay.addAll(grams(m.getModuleName() + " " + m.getModulePath() + " "
                    + (m.getResponsibility() == null ? "" : m.getResponsibility()) + " "
                    + (m.getPackagePrefix() == null ? "" : m.getPackagePrefix())));
        }
        return hay;
    }

    private List<Map<String, Object>> matchedModules(Set<String> src, List<RepoModule> modules) {
        List<Map<String, Object>> hits = new ArrayList<>();
        for (RepoModule m : modules) {
            Set<String> moduleHay = grams(m.getModuleName() + " " + m.getModulePath() + " "
                    + (m.getResponsibility() == null ? "" : m.getResponsibility()));
            BigDecimal moduleScore = score(src, moduleHay);
            if (moduleScore.signum() > 0) {
                Map<String, Object> hit = new LinkedHashMap<>();
                hit.put("modulePath", m.getModulePath());
                hit.put("moduleName", m.getModuleName());
                hit.put("score", moduleScore);
                hit.put("reason", "命中模块「" + (m.getModuleName() == null ? m.getModulePath() : m.getModuleName()) + "」");
                hits.add(hit);
            }
        }
        hits.sort((a, b) -> ((BigDecimal) b.get("score")).compareTo((BigDecimal) a.get("score")));
        return hits;
    }

    private RepoLinkVO suggestReqLinkVO(Repo repo, BigDecimal confidence, String matchedModulesJson, Set<String> src) {
        return new RepoLinkVO(null, null, null, repo.getId(), repo.getName(), repo.getRepoKey(), null,
                LinkSource.AI.name(), LinkSource.AI.getLabel(), "建议（低于阈值未落库）：" + reason(src),
                confidence, matchedModulesJson, false, null, null, null, null);
    }

    private RepoLinkVO suggestStoryLinkVO(Repo repo, String modulePath, BigDecimal confidence, Set<String> src) {
        return new RepoLinkVO(null, null, null, repo.getId(), repo.getName(), repo.getRepoKey(), modulePath,
                LinkSource.AI.name(), LinkSource.AI.getLabel(), "建议（低于阈值未落库）：" + reason(src),
                confidence, null, false, null, null, null, null);
    }

    private String snapshot(Long repoId, LinkSource source, String reason) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("repoId", repoId);
        m.put("source", source == null ? null : source.name());
        m.put("reason", reason);
        return JsonUtil.toJson(m);
    }

    private String reason(Set<String> src) {
        StringBuilder sb = new StringBuilder("命中关键词：");
        int i = 0;
        for (String g : src) {
            if (i >= 5) break;
            if (i > 0) sb.append("、");
            sb.append(g);
            i++;
        }
        sb.append("，匹配仓库档案职责/模块职责");
        return sb.toString();
    }

    /** 关键词切分（中文 2-gram + 英文/数字词）。 */
    private Set<String> grams(String text) {
        Set<String> set = new HashSet<>();
        if (text == null || text.isBlank()) {
            return set;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        StringBuilder run = new StringBuilder();
        boolean runCjk = false;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            boolean cjk = isCjk(c);
            boolean word = Character.isLetterOrDigit(c);
            if (cjk) {
                if (run.length() > 0 && !runCjk) {
                    addLatin(run, set);
                    run.setLength(0);
                }
                run.append(c);
                runCjk = true;
            } else if (word) {
                if (run.length() > 0 && runCjk) {
                    addCjk(run, set);
                    run.setLength(0);
                }
                run.append(c);
                runCjk = false;
            } else {
                if (run.length() > 0) {
                    if (runCjk) addCjk(run, set);
                    else addLatin(run, set);
                    run.setLength(0);
                }
            }
        }
        if (run.length() > 0) {
            if (runCjk) addCjk(run, set);
            else addLatin(run, set);
        }
        return set;
    }

    private void addCjk(StringBuilder run, Set<String> set) {
        String s = run.toString();
        for (int i = 0; i + 1 < s.length(); i++) {
            set.add(s.substring(i, i + 2));
        }
        if (s.length() == 1) {
            set.add(s);
        }
    }

    private void addLatin(StringBuilder run, Set<String> set) {
        String s = run.toString();
        if (s.length() >= 2) {
            set.add(s);
        }
    }

    private boolean isCjk(char c) {
        return c >= 0x4E00 && c <= 0x9FFF;
    }

    private BigDecimal score(Set<String> src, Set<String> hay) {
        if (src.isEmpty() || hay.isEmpty()) {
            return BigDecimal.ZERO;
        }
        int inter = 0;
        for (String g : src) {
            if (hay.contains(g)) {
                inter++;
            }
        }
        return BigDecimal.valueOf(inter)
                .divide(BigDecimal.valueOf(src.size()), 4, RoundingMode.HALF_UP);
    }

    private void requireRequirement(Long requirementId) {
        if (!requirementRepository.existsById(requirementId)) {
            throw BusinessException.notFound("需求不存在: " + requirementId);
        }
    }

    private void requireStory(Long userStoryId) {
        if (!userStoryRepository.existsById(userStoryId)) {
            throw BusinessException.notFound("用户故事不存在: " + userStoryId);
        }
    }

    private String repoName(Long repoId) {
        return repoId == null ? null : repoRepository.findById(repoId).map(Repo::getName).orElse(null);
    }

    private String repoKey(Long repoId) {
        return repoId == null ? null : repoRepository.findById(repoId).map(Repo::getRepoKey).orElse(null);
    }
}
