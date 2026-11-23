package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.*;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 需求服务：上传/更新说明书（覆盖）/列表（分组+里程碑预警）/详情（瞬时状态视图）/8 阶段节点。
 */
@Service
public class RequirementService {

    private final RequirementRepository requirementRepository;
    private final RequirementPlanRepository planRepository;
    private final FeatureRepository featureRepository;
    private final UserStoryRepository userStoryRepository;
    private final StageApprovalRepository stageApprovalRepository;
    private final StageBlockRecordRepository blockRecordRepository;
    private final DocumentParserService documentParserService;
    private final CodeGenerator codeGenerator;
    private final PipelineService pipelineService;
    private final MilestoneService milestoneService;
    private final SubmitTestService submitTestService;
    private final StageRolePolicy stageRolePolicy;
    private final RbacService rbacService;
    private final IdGenerator idGenerator;
    private final GenerationTaskRepository generationTaskRepository;

    public RequirementService(RequirementRepository requirementRepository,
                              RequirementPlanRepository planRepository,
                              FeatureRepository featureRepository,
                              UserStoryRepository userStoryRepository,
                              StageApprovalRepository stageApprovalRepository,
                              StageBlockRecordRepository blockRecordRepository,
                              DocumentParserService documentParserService,
                              CodeGenerator codeGenerator,
                              PipelineService pipelineService,
                              MilestoneService milestoneService,
                              SubmitTestService submitTestService,
                              StageRolePolicy stageRolePolicy,
                              RbacService rbacService,
                              IdGenerator idGenerator,
                              GenerationTaskRepository generationTaskRepository) {
        this.requirementRepository = requirementRepository;
        this.planRepository = planRepository;
        this.featureRepository = featureRepository;
        this.userStoryRepository = userStoryRepository;
        this.stageApprovalRepository = stageApprovalRepository;
        this.blockRecordRepository = blockRecordRepository;
        this.documentParserService = documentParserService;
        this.codeGenerator = codeGenerator;
        this.pipelineService = pipelineService;
        this.milestoneService = milestoneService;
        this.submitTestService = submitTestService;
        this.stageRolePolicy = stageRolePolicy;
        this.rbacService = rbacService;
        this.idGenerator = idGenerator;
        this.generationTaskRepository = generationTaskRepository;
    }

    /** 上传需求（新建）：解析 → 落库 → AI 评审 → 进入需求待评审（卡点①）。 */
    @Transactional
    public Requirement upload(Long planId, String title, MultipartFile file, User submitter) throws IOException {
        RequirementPlan plan = planRepository.findById(planId)
                .orElseThrow(() -> BusinessException.notFound("需求计划不存在: " + planId));
        String content = documentParserService.extractText(file.getOriginalFilename(), file.getBytes());
        if (content.isBlank()) {
            throw new BusinessException(400, "文件解析成功但正文为空，无法进入评审");
        }
        Requirement req = new Requirement();
        req.setId(idGenerator.nextId());
        req.setCode(codeGenerator.nextRequirementCode(plan.getPlanCode()));
        req.setTitle(title == null || title.isBlank()
                ? Objects.requireNonNull(file.getOriginalFilename()).replaceFirst("\\.[^.]+$", "") : title);
        req.setContentText(content);
        req.setSourceFilename(file.getOriginalFilename());
        req.setSourceUrl("requirement-docs/" + req.getId() + "/" + file.getOriginalFilename());
        req.setPlanId(planId);
        req.setStatus(RequirementStatus.PENDING_REVIEW);
        req.setSubmitterId(submitter.getId());
        req.setCurrentOwnerId(submitter.getId());
        req.setCreatedAt(Instant.now());
        req.setUpdatedAt(Instant.now());
        requirementRepository.save(req);
        pipelineService.runInitialReview(req);
        return req;
    }

    /** 更新说明书（覆盖，不留版本历史）：重新解析 → 重回需求待评审重新评审。 */
    @Transactional
    public Requirement updateDocument(Long id, MultipartFile file, User operator) throws IOException {
        Requirement req = getOrThrow(id);
        String content = documentParserService.extractText(file.getOriginalFilename(), file.getBytes());
        if (content.isBlank()) {
            throw new BusinessException(400, "文件解析成功但正文为空");
        }
        req.setContentText(content);
        req.setSourceFilename(file.getOriginalFilename());
        req.setSourceUrl("requirement-docs/" + req.getId() + "/" + file.getOriginalFilename());
        req.setUpdatedAt(Instant.now());
        // 重回「需求待评审」重新评审（已生成下游产物默认保留并提示重新生成）
        if (req.getStatus() != RequirementStatus.PENDING_REVIEW
                && req.getStatus() != RequirementStatus.SUPPLEMENTING) {
            req.setStatus(RequirementStatus.PENDING_REVIEW);
        }
        requirementRepository.save(req);
        pipelineService.runInitialReview(req);
        return req;
    }

    /** 设定里程碑日期。 */
    @Transactional
    public Requirement updateMilestones(Long id, LocalDate devDate, LocalDate testDate, LocalDate releaseDate) {
        Requirement req = getOrThrow(id);
        req.setPlanDevDate(devDate);
        req.setPlanTestDate(testDate);
        req.setPlanReleaseDate(releaseDate);
        req.setUpdatedAt(Instant.now());
        return requirementRepository.save(req);
    }

    /** 归档/取消归档。 */
    @Transactional
    public Requirement setArchived(Long id, boolean archived) {
        Requirement req = getOrThrow(id);
        req.setArchived(archived);
        req.setUpdatedAt(Instant.now());
        return requirementRepository.save(req);
    }

    public Requirement getOrThrow(Long id) {
        return requirementRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + id));
    }

    /** 列表（在办/已归档 + 按计划分组）。 */
    public List<Map<String, Object>> list(boolean archived) {
        List<Requirement> requirements = requirementRepository.findByArchived(archived).stream()
                .sorted(Comparator.comparing(Requirement::getCreatedAt).reversed())
                .toList();
        // 处方 3（1003 → 2 条）：先批量预取 plan 建 Map，再逐行装配，避免逐行 findById
        Map<Long, RequirementPlan> planMap = prefetchPlans(requirements);
        return requirements.stream().map(req -> toListVO(req, planMap)).toList();
    }

    /**
     * 全局搜索（v1.1 TopBar）：编号/标题模糊、大小写不敏感、按 {@code updatedAt DESC}。
     *
     * <p>轻量返回 {@code id/code/title/status/statusLabel/updatedAt}；{@code keyword} trim 后为空
     * 返回空列表，长度 &gt; 100 返回 400；{@code limit} 钳制到 1..20（默认 8 由 Controller 传）。</p>
     */
    public List<Map<String, Object>> search(String keyword, int limit) {
        String trimmed = keyword == null ? "" : keyword.trim();
        if (trimmed.isEmpty()) {
            return List.of();
        }
        if (trimmed.length() > 100) {
            throw new BusinessException(400, "搜索关键字长度不能超过 100");
        }
        int safeLimit = Math.min(20, Math.max(1, limit));
        return requirementRepository.searchByKeyword(trimmed, PageRequest.of(0, safeLimit)).stream()
                .map(req -> {
                    Map<String, Object> vo = new LinkedHashMap<>();
                    vo.put("id", req.getId());
                    vo.put("code", req.getCode());
                    vo.put("title", req.getTitle());
                    vo.put("status", req.getStatus());
                    vo.put("statusLabel", req.getStatus().getLabel());
                    vo.put("updatedAt", req.getUpdatedAt());
                    return vo;
                })
                .toList();
    }

    /** 批量预取计划（同一批需求去重后一次 {@code findAllById}）。 */
    private Map<Long, RequirementPlan> prefetchPlans(List<Requirement> requirements) {
        List<Long> planIds = requirements.stream()
                .map(Requirement::getPlanId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (planIds.isEmpty()) {
            return Map.of();
        }
        return planRepository.findAllById(planIds).stream()
                .collect(Collectors.toMap(RequirementPlan::getId, p -> p));
    }

    /**
     * 需求管理页 Tab 计数（在办 / 已归档）。
     *
     * <p>以数据库 {@code COUNT} 为唯一权威口径，**不**取列表长度：列表只装当前激活 Tab 的数据，
     * 拿它当另一个 Tab 的数字必然错位（切换瞬间还会把上一 Tab 的条数当成当前 Tab 的）。
     * key 固定为 {@code doing}（archived=false）/ {@code archived}（archived=true），
     * 与 {@link #list(boolean)} 的筛选条件逐字对应，两者恒等。</p>
     */
    public Map<String, Object> counts() {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("doing", requirementRepository.countByArchived(false));
        vo.put("archived", requirementRepository.countByArchived(true));
        return vo;
    }

    public Map<String, Object> toListVO(Requirement req) {
        return toListVO(req, prefetchPlans(List.of(req)));
    }

    /**
     * 列表行 VO（plan 走预取 Map，缺失/历史空 planId 时不输出 planCode/planName——与改造前
     * {@code findById().ifPresent()} 口径逐字一致）。
     */
    public Map<String, Object> toListVO(Requirement req, Map<Long, RequirementPlan> planMap) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", req.getId());
        vo.put("code", req.getCode());
        vo.put("title", req.getTitle());
        vo.put("planId", req.getPlanId());
        RequirementPlan plan = req.getPlanId() == null ? null : planMap.get(req.getPlanId());
        if (plan != null) {
            vo.put("planCode", plan.getPlanCode());
            vo.put("planName", plan.getName());
        }
        vo.put("status", req.getStatus());
        vo.put("statusLabel", req.getStatus().getLabel());
        vo.put("archived", req.getArchived());
        vo.put("totalScore", req.getTotalScore());
        vo.put("p0Unclosed", req.getP0Unclosed());
        vo.put("p1Unclosed", req.getP1Unclosed());
        vo.put("decision", req.getDecision());
        vo.put("decisionLabel", req.getDecision() == null ? null : req.getDecision().getLabel());
        vo.put("planDevDate", req.getPlanDevDate());
        vo.put("planTestDate", req.getPlanTestDate());
        vo.put("planReleaseDate", req.getPlanReleaseDate());
        vo.put("milestoneWarning", milestoneService.warningOf(req));
        vo.put("createdAt", req.getCreatedAt());
        return vo;
    }

    /** 顶部需求级汇总（含提测进度 X/Y 特性）。 */
    public Map<String, Object> summary(Long id) {
        Requirement req = getOrThrow(id);
        Map<String, Object> vo = toListVO(req);
        vo.put("featureCount", featureRepository.countByRequirementIdAndActiveTrue(id));
        vo.put("storyCount", userStoryRepository.findByRequirementId(id).size());
        vo.put("submitTestProgress", submitTestService.summaryOfRequirement(id));
        return vo;
    }

    /**
     * 8 阶段节点图（节点可点击 + 卡点标记 + canConfirm + 通过人/时间 + BLOCKED 态）。
     */
    public List<Map<String, Object>> stages(Long id, Long operatorId) {
        Requirement req = getOrThrow(id);
        Set<String> roleCodes = operatorId == null ? Set.of() : rbacService.roleCodesOf(operatorId);
        Integer currentOrder = req.getStatus().stageOrder();
        StageBlockRecord currentBlock = pipelineService.currentBlock(id);
        if (req.getStatus() == RequirementStatus.BLOCKED && currentBlock != null) {
            currentOrder = currentBlock.getStage().getOrder();
        }
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (MergedStageEnum stage : MergedStageEnum.values()) {
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("stage", stage.name());
            node.put("order", stage.getOrder());
            node.put("label", stage.getLabel());
            node.put("confirmGate", stage.isConfirmGate());
            node.put("autoLoop", stage.isAutoLoop());
            node.put("confirmButtonText", stage.getConfirmButtonText());
            String nodeStatus;
            if (req.getStatus() == RequirementStatus.COMPLETED || stage.getOrder() < currentOrder) {
                nodeStatus = "DONE";
            } else if (stage.getOrder() == currentOrder) {
                if (req.getStatus() == RequirementStatus.BLOCKED && currentBlock != null
                        && currentBlock.getStage() == stage) {
                    nodeStatus = "BLOCKED";
                } else if (req.getStatus().isWaitingConfirm()) {
                    nodeStatus = "WAITING_CONFIRM";
                } else {
                    nodeStatus = "IN_PROGRESS";
                }
            } else {
                nodeStatus = "PENDING";
            }
            node.put("status", nodeStatus);
            node.put("canConfirm", stage.isConfirmGate()
                    && "WAITING_CONFIRM".equals(nodeStatus)
                    && stageRolePolicy.canConfirm(stage, roleCodes));
            node.put("canBlockAction", "BLOCKED".equals(nodeStatus));
            // 打回上下文（只增字段，不改既有字段，避免前端与既有测试漂移）
            node.put("rejectCount", consecutiveRejects(id, stage.name()));
            node.put("lastRejectTarget", lastRejectTarget(id, stage.name()));
            node.put("generationRunning", isGenerating(id, stage));
            // 留痕：通过人 + 通过时间
            stageApprovalRepository.findTopByRequirementIdAndStageAndActionOrderByOperateTimeDescIdDesc(
                    id, stage.name(), StageAction.APPROVE).ifPresent(approval -> {
                node.put("approvedBy", approval.getOperatorName());
                node.put("approvedAt", approval.getOperateTime());
            });
            nodes.add(node);
        }
        return nodes;
    }

    /** 详情（瞬时状态视图：基本信息 + 当前状态 + 清单计数）。 */
    public Map<String, Object> detail(Long id, Long operatorId) {
        Map<String, Object> vo = summary(id);
        vo.put("stages", stages(id, operatorId));
        vo.put("currentBlock", Optional.ofNullable(pipelineService.currentBlock(id)).map(b -> {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", b.getId());
            m.put("stage", b.getStage());
            m.put("stageLabel", b.getStage().getLabel());
            m.put("reason", b.getReason());
            m.put("retryRounds", b.getRetryRounds());
            m.put("maxRetryRounds", b.getMaxRetryRounds());
            return m;
        }).orElse(null));
        return vo;
    }

    /**
     * 「自上次通过以来的连续打回次数」（与 {@code StageRejectService#consecutiveRejects} 同口径，
     * 在详情里就地计算避免 RequirementService → StageRejectService 的额外依赖）。
     */
    private int consecutiveRejects(Long requirementId, String stage) {
        int count = 0;
        for (StageApproval approval : stageApprovalRepository
                .findByRequirementIdAndStageOrderByOperateTimeAsc(requirementId, stage)) {
            if (approval.getAction() == StageAction.APPROVE || approval.getAction() == StageAction.ROLLBACK) {
                count = 0;
            } else if (approval.getAction() == StageAction.REJECT) {
                count++;
            }
        }
        return count;
    }

    /** 该阶段最近一次打回去向（前端据此渲染「已按意见重生成」等文案）。 */
    private String lastRejectTarget(Long requirementId, String stage) {
        return stageApprovalRepository
                .findTopByRequirementIdAndStageAndActionOrderByOperateTimeDescIdDesc(requirementId, stage, StageAction.REJECT)
                .map(approval -> approval.getRejectTarget() == null ? null : approval.getRejectTarget().name())
                .orElse(null);
    }

    /** 该阶段是否有进行中的生成任务。 */
    private boolean isGenerating(Long requirementId, MergedStageEnum stage) {
        return !generationTaskRepository.findByRequirementIdAndStageInAndStateIn(requirementId,
                        List.of(stage), List.of(com.bank.aird.enums.GenerationState.PENDING,
                                com.bank.aird.enums.GenerationState.RUNNING))
                .isEmpty();
    }

    /** 里程碑预警需求集（工作台/列表高亮）。 */
    public List<Map<String, Object>> milestoneWarnings() {
        return requirementRepository.findByArchived(false).stream()
                .filter(r -> milestoneService.warningOf(r) != null)
                .map(r -> {
                    Map<String, Object> m = new LinkedHashMap<String, Object>();
                    m.put("id", r.getId());
                    m.put("code", r.getCode());
                    m.put("title", r.getTitle());
                    m.put("warning", milestoneService.warningOf(r));
                    return m;
                }).toList();
    }
}
