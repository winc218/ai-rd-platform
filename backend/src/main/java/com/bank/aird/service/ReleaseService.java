package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.*;
import com.bank.aird.enums.ItemTypeEnum;
import com.bank.aird.enums.ReleaseStatus;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 投产计划服务：三层级加入（自动带全下级）+ 级联 selectable 计算 + 逐项删除 +
 * 状态机推进 + 双版本 HTML 导出（dev/business）。
 *
 * <p>唯一性规则：故事全局唯一（跨计划不可重复加入）；需求/特性跨计划可重复但本清单内唯一。</p>
 */
@Service
public class ReleaseService {

    private final ReleasePlanRepository releasePlanRepository;
    private final ReleaseItemRepository releaseItemRepository;
    private final RequirementRepository requirementRepository;
    private final FeatureRepository featureRepository;
    private final UserStoryRepository userStoryRepository;
    private final PhaseGateService phaseGateService;
    private final UserStoryService userStoryService;
    private final UserService userService;
    private final CodeGenerator codeGenerator;
    private final AuditLogService auditLogService;
    private final ReleaseHtmlRenderer htmlRenderer;
    private final ExportRecordRepository exportRecordRepository;
    private final IdGenerator idGenerator;

    public ReleaseService(ReleasePlanRepository releasePlanRepository,
                          ReleaseItemRepository releaseItemRepository,
                          RequirementRepository requirementRepository,
                          FeatureRepository featureRepository,
                          UserStoryRepository userStoryRepository,
                          PhaseGateService phaseGateService,
                          UserStoryService userStoryService,
                          UserService userService,
                          CodeGenerator codeGenerator,
                          AuditLogService auditLogService,
                          ReleaseHtmlRenderer htmlRenderer,
                          ExportRecordRepository exportRecordRepository,
                          IdGenerator idGenerator) {
        this.releasePlanRepository = releasePlanRepository;
        this.releaseItemRepository = releaseItemRepository;
        this.requirementRepository = requirementRepository;
        this.featureRepository = featureRepository;
        this.userStoryRepository = userStoryRepository;
        this.phaseGateService = phaseGateService;
        this.userStoryService = userStoryService;
        this.userService = userService;
        this.codeGenerator = codeGenerator;
        this.auditLogService = auditLogService;
        this.htmlRenderer = htmlRenderer;
        this.exportRecordRepository = exportRecordRepository;
        this.idGenerator = idGenerator;
    }

    // ---------- 计划 CRUD ----------

    @Transactional
    public ReleasePlan create(String name, LocalDate releaseDate, User operator) {
        ReleasePlan plan = new ReleasePlan();
        plan.setId(idGenerator.nextId());
        plan.setReleaseCode(codeGenerator.nextReleaseCode(
                releaseDate != null ? releaseDate.getYear() : LocalDate.now().getYear()));
        plan.setName(name);
        plan.setReleaseDate(releaseDate);
        plan.setStatus(ReleaseStatus.DRAFT);
        plan.setCreatedBy(operator.getId());
        plan.setCreatedAt(Instant.now());
        plan.setUpdatedAt(Instant.now());
        releasePlanRepository.save(plan);
        auditLogService.log(null, operator.getId(), operator.getName(), "RELEASE_PLAN_CREATE",
                null, null, Map.of("releaseCode", plan.getReleaseCode()));
        return plan;
    }

    public List<Map<String, Object>> list() {
        return releasePlanRepository.findAll().stream()
                .sorted(Comparator.comparing(ReleasePlan::getCreatedAt).reversed())
                .map(this::toVO).toList();
    }

    public Map<String, Object> toVO(ReleasePlan plan) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", plan.getId());
        vo.put("releaseCode", plan.getReleaseCode());
        vo.put("name", plan.getName());
        vo.put("releaseDate", plan.getReleaseDate());
        vo.put("status", plan.getStatus());
        vo.put("statusLabel", plan.getStatus().getLabel());
        vo.put("exportMode", plan.getStatus().exportMode());
        vo.put("itemCount", releaseItemRepository.findByReleasePlanIdOrderByIdAsc(plan.getId()).size());
        vo.put("createdAt", plan.getCreatedAt());
        return vo;
    }

    public ReleasePlan getOrThrow(Long id) {
        return releasePlanRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("投产计划不存在: " + id));
    }

    // ---------- 级联 selectable 计算（加入投产项弹窗数据源） ----------

    /**
     * 三层级候选树（需求→特性→故事），只包含「尚有剩余可加入对象」的容器与候选故事。
     *
     * <p><b>口径（隐藏而非置灰）</b>：不合格对象一律<i>从候选中彻底过滤</i>，不再以置灰形式展示。
     * 各层级判定规则不同，<b>不能一刀切</b>，区别如下：</p>
     * <ol>
     *   <li><b>故事（叶子，严格隐藏）</b>：仅 8 阶段全部通过的需求下的故事可加入；已在本计划 /
     *       已在其他计划（故事全局唯一）→ <b>隐藏</b>。</li>
     *   <li><b>特性（容器，按「剩余可加入」判断）</b>：<b>不</b>看「特性本身是否已在本计划」，
     *       只看其下过滤后是否还有可加入的故事：{@code storyNodes.isEmpty()} → 隐藏。</li>
     *   <li><b>需求（容器，按「剩余可加入」判断）</b>：<b>不</b>看「需求本身是否已在本计划」，
     *       只看其下是否还有剩余特性：{@code featureNodes.isEmpty()} → 隐藏。</li>
     * </ol>
     *
     * <p><b>为什么特性/需求不能按「父项已在计划」直接跳过（勿改回去！）</b>：
     * {@link #addItem(Long, ItemTypeEnum, Long, User)} 在加入 {@code USER_STORY} 时会调用
     * {@link #ensureRequirementItem} + {@link #ensureFeatureItem} <b>自动补齐父需求、父特性</b>
     * 为投产项。若候选树按「父项已在本计划 → 整棵隐藏」过滤，则会出现以下功能残疾：
     * 加入某需求下的第 1 个故事 → 父需求被自动补齐为投产项 → 下次打开弹窗时该需求整条消失
     * → 同需求下<b>剩余未加入的兄弟故事再也加不进去</b>。
     * 用户口径是「避免列表过长、不重复展示已加过的」，而非「加一个就锁死整棵需求」，
     * 因此父项只作为<b>容器</b>展示，是否出现完全由「其下是否还有剩余可加入对象」决定。</p>
     *
     * <p>由此得到的期望行为：</p>
     * <ul>
     *   <li>某需求已加入计划，但仍有未加入的故事 → 该需求与特性<b>仍出现在候选里</b>（容器展示），
     *       可继续把剩余故事加进去；</li>
     *   <li>某特性下所有故事都已加入 → 该特性自动消失；</li>
     *   <li>某需求下所有特性都没有剩余可加入故事 → 该需求自动消失；</li>
     *   <li>一棵树全空 → 返回 {@code []}（前端据此展示「暂无可加入的投产项」空态）。</li>
     * </ul>
     *
     * <p>{@code selectable} / {@code disabledReason} 两个字段为历史前端契约而保留，
     * 在隐藏口径下恒为 {@code true} / {@code null}（不再出现「已在清单中」的置灰项）。</p>
     *
     * @param releasePlanId 当前投产计划 ID（用于排除本计划/其他计划已加入的<b>故事</b>）
     * @return 候选树（需求 → 特性 → 故事），可能为空列表
     */
    public List<Map<String, Object>> selectableTree(Long releasePlanId) {
        // 处方 2（3051 → 5 条）：计划 / 全部 USER_STORY 投产项 / 已完成需求 / 特性 / 故事，各 1 条 SQL，
        // 其余全部内存组装；输出结构、字段与隐藏口径与改造前逐字段一致。
        Set<Long> cancelledPlanIds = new HashSet<>();
        for (ReleasePlan plan : releasePlanRepository.findAll()) {
            if (plan.getStatus() == ReleaseStatus.CANCELLED) {
                cancelledPlanIds.add(plan.getId());
            }
        }
        Set<Long> storyIdsInThisPlan = new HashSet<>();
        Set<Long> storyIdsInOtherPlans = new HashSet<>();
        for (ReleaseItem item : releaseItemRepository.findByItemType(ItemTypeEnum.USER_STORY)) {
            if (Objects.equals(item.getReleasePlanId(), releasePlanId)) {
                storyIdsInThisPlan.add(item.getItemId());
            } else if (!cancelledPlanIds.contains(item.getReleasePlanId())) {
                // 故事的「全局唯一」只看未取消的计划（与改造前 storyIdsInOtherPlans 口径逐字一致）
                storyIdsInOtherPlans.add(item.getItemId());
            }
        }

        List<Requirement> completed = requirementRepository
                .findByArchivedAndStatus(false, RequirementStatus.COMPLETED);
        if (completed.isEmpty()) {
            return List.of();
        }
        List<Feature> features = featureRepository.findByRequirementIdIn(
                completed.stream().map(Requirement::getId).toList());
        Map<Long, List<Feature>> featuresByRequirement = features.stream()
                .collect(Collectors.groupingBy(Feature::getRequirementId));
        List<Long> featureIds = features.stream().map(Feature::getId).toList();
        Map<Long, List<UserStory>> storiesByFeature = featureIds.isEmpty() ? Map.of()
                : userStoryRepository.findByFeatureIdInAndActiveTrue(featureIds).stream()
                .collect(Collectors.groupingBy(UserStory::getFeatureId));

        List<Map<String, Object>> tree = new ArrayList<>();
        for (Requirement req : completed) {
            List<Map<String, Object>> featureNodes = new ArrayList<>();
            for (Feature feature : featuresByRequirement.getOrDefault(req.getId(), List.of())) {
                List<Map<String, Object>> storyNodes = new ArrayList<>();
                for (UserStory story : storiesByFeature.getOrDefault(feature.getId(), List.of())) {
                    if (storyIdsInThisPlan.contains(story.getId())
                            || storyIdsInOtherPlans.contains(story.getId())) {
                        continue; // 故事已加入投产（本计划 / 其他计划，故事全局唯一）→ 隐藏
                    }
                    storyNodes.add(candidateNode("USER_STORY", story.getId(),
                            story.getCode() + " " + story.getTitle()));
                }
                if (storyNodes.isEmpty()) {
                    continue; // 过滤后无任何可加入故事 → 特性隐藏（空特性不可选）
                }
                Map<String, Object> featureNode = candidateNode("FEATURE", feature.getId(),
                        feature.getCode() + " " + feature.getName());
                featureNode.put("children", storyNodes);
                featureNodes.add(featureNode);
            }
            if (featureNodes.isEmpty()) {
                continue; // 过滤后无任何可加入特性 → 需求隐藏（空需求不可选）
            }
            Map<String, Object> reqNode = candidateNode("REQUIREMENT", req.getId(),
                    req.getCode() + " " + req.getTitle());
            reqNode.put("children", featureNodes);
            tree.add(reqNode);
        }
        return tree;
    }

    /**
     * 候选节点（隐藏口径）：{@code selectable} 恒 true、{@code disabledReason} 恒 null。
     *
     * <p>两个字段保留只为不破坏既有前端契约；真正的「已加入」判定已前移为过滤条件，
     * 候选列表里不会再出现置灰项。</p>
     */
    private Map<String, Object> candidateNode(String type, Long id, String name) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("key", type + "-" + id);
        node.put("type", type);
        node.put("id", id);
        node.put("name", name);
        node.put("selectable", true);
        node.put("disabledReason", null);
        return node;
    }

    // ---------- 加入投产项（三层级自动带全下级） ----------

    /**
     * 加入投产项：需求→自动带全特性+故事；特性→自动带全故事；故事→仅该条。
     * 校验：故事 8 阶段全过 + 故事全局唯一 + 需求/特性本清单唯一。
     */
    @Transactional
    public void addItem(Long planId, ItemTypeEnum type, Long itemId, User operator) {
        ReleasePlan plan = getOrThrow(planId);
        assertEditable(plan);
        switch (type) {
            case USER_STORY -> {
                UserStory story = getStoryOrThrow(itemId);
                phaseGateService.assertAllPassed(itemId);
                assertStoryGloballyUnique(planId, itemId, story.getCode());
                Feature feature = story.getFeatureId() == null ? null
                        : featureRepository.findById(story.getFeatureId()).orElse(null);
                Requirement req = requirementRepository.findById(story.getRequirementId()).orElse(null);
                Long reqItemId = ensureRequirementItem(planId, req);
                Long featureItemId = feature == null ? null
                        : ensureFeatureItem(planId, feature, reqItemId);
                insertItem(planId, ItemTypeEnum.USER_STORY, story.getId(),
                        story.getCode() + " " + story.getTitle(), featureItemId != null ? featureItemId : reqItemId);
            }
            case FEATURE -> {
                Feature feature = featureRepository.findById(itemId)
                        .orElseThrow(() -> BusinessException.notFound("特性不存在: " + itemId));
                List<UserStory> stories = userStoryRepository.findByFeatureId(itemId);
                if (stories.isEmpty()) {
                    throw new BusinessException(400, "该特性下无用户故事");
                }
                for (UserStory s : stories) {
                    phaseGateService.assertAllPassed(s.getId());
                }
                Requirement req = requirementRepository.findById(feature.getRequirementId()).orElse(null);
                Long reqItemId = ensureRequirementItem(planId, req);
                Long featureItemId = ensureFeatureItem(planId, feature, reqItemId);
                for (UserStory s : stories) {
                    if (!releaseItemRepository.existsByReleasePlanIdAndItemTypeAndItemId(
                            planId, ItemTypeEnum.USER_STORY, s.getId())) {
                        assertStoryGloballyUnique(planId, s.getId(), s.getCode());
                        insertItem(planId, ItemTypeEnum.USER_STORY, s.getId(),
                                s.getCode() + " " + s.getTitle(), featureItemId);
                    }
                }
            }
            case REQUIREMENT -> {
                Requirement req = requirementRepository.findById(itemId)
                        .orElseThrow(() -> BusinessException.notFound("需求不存在: " + itemId));
                if (req.getStatus() != RequirementStatus.COMPLETED) {
                    throw new BusinessException(400, "需求「" + req.getCode() + "」未完成 8 阶段全流程，不可加入投产");
                }
                Long reqItemId = ensureRequirementItem(planId, req);
                for (Feature feature : featureRepository.findByRequirementId(itemId)) {
                    Long featureItemId = ensureFeatureItem(planId, feature, reqItemId);
                    for (UserStory s : userStoryRepository.findByFeatureId(feature.getId())) {
                        phaseGateService.assertAllPassed(s.getId());
                        if (!releaseItemRepository.existsByReleasePlanIdAndItemTypeAndItemId(
                                planId, ItemTypeEnum.USER_STORY, s.getId())) {
                            assertStoryGloballyUnique(planId, s.getId(), s.getCode());
                            insertItem(planId, ItemTypeEnum.USER_STORY, s.getId(),
                                    s.getCode() + " " + s.getTitle(), featureItemId);
                        }
                    }
                }
            }
        }
        auditLogService.log(null, operator.getId(), operator.getName(), "RELEASE_ITEM_ADD",
                null, null, Map.of("planId", planId, "type", type.name(), "itemId", itemId));
    }

    private void assertStoryGloballyUnique(Long planId, Long storyId, String storyCode) {
        for (ReleaseItem item : releaseItemRepository.findByItemTypeAndItemId(ItemTypeEnum.USER_STORY, storyId)) {
            ReleasePlan owner = releasePlanRepository.findById(item.getReleasePlanId()).orElse(null);
            if (owner != null && owner.getStatus() != ReleaseStatus.CANCELLED) {
                if (owner.getId().equals(planId)) {
                    throw BusinessException.conflict("故事「" + storyCode + "」已在本投产清单中");
                }
                throw BusinessException.conflict("故事「" + storyCode + "」已加入投产计划「"
                        + owner.getName() + "」（故事全局唯一）");
            }
        }
    }

    private Long ensureRequirementItem(Long planId, Requirement req) {
        if (req == null) {
            return null;
        }
        return releaseItemRepository.findByReleasePlanIdAndItemType(planId, ItemTypeEnum.REQUIREMENT)
                .stream().filter(i -> i.getItemId().equals(req.getId())).findFirst()
                .map(ReleaseItem::getId)
                .orElseGet(() -> insertItem(planId, ItemTypeEnum.REQUIREMENT, req.getId(),
                        req.getCode() + " " + req.getTitle(), null));
    }

    private Long ensureFeatureItem(Long planId, Feature feature, Long parentId) {
        return releaseItemRepository.findByReleasePlanIdAndItemType(planId, ItemTypeEnum.FEATURE)
                .stream().filter(i -> i.getItemId().equals(feature.getId())).findFirst()
                .map(ReleaseItem::getId)
                .orElseGet(() -> insertItem(planId, ItemTypeEnum.FEATURE, feature.getId(),
                        feature.getCode() + " " + feature.getName(), parentId));
    }

    private Long insertItem(Long planId, ItemTypeEnum type, Long itemId, String name, Long parentId) {
        ReleaseItem item = new ReleaseItem();
        item.setId(idGenerator.nextId());
        item.setReleasePlanId(planId);
        item.setItemType(type);
        item.setItemId(itemId);
        item.setItemName(name);
        item.setParentId(parentId);
        item.setCreatedAt(Instant.now());
        releaseItemRepository.save(item);
        return item.getId();
    }

    /** 逐项删除（与批量加入解耦：删特性节点默认保留其下故事项，故事项挂到需求节点）。 */
    @Transactional
    public void removeItem(Long planId, Long releaseItemId, User operator) {
        ReleasePlan plan = getOrThrow(planId);
        assertEditable(plan);
        ReleaseItem item = releaseItemRepository.findById(releaseItemId)
                .orElseThrow(() -> BusinessException.notFound("投产项不存在: " + releaseItemId));
        if (!item.getReleasePlanId().equals(planId)) {
            throw new BusinessException(400, "投产项不属于该计划");
        }
        // 删除特性节点：其下故事项重挂到该特性的父节点（默认保留故事）
        List<ReleaseItem> all = releaseItemRepository.findByReleasePlanIdOrderByIdAsc(planId);
        for (ReleaseItem child : all) {
            if (releaseItemId.equals(child.getParentId())) {
                child.setParentId(item.getParentId());
                releaseItemRepository.save(child);
            }
        }
        releaseItemRepository.delete(item);
        auditLogService.log(null, operator.getId(), operator.getName(), "RELEASE_ITEM_REMOVE",
                null, null, Map.of("planId", planId, "itemName", item.getItemName()));
    }

    private void assertEditable(ReleasePlan plan) {
        if (plan.getStatus() != ReleaseStatus.DRAFT && plan.getStatus() != ReleaseStatus.PENDING_CONFIRM) {
            throw BusinessException.conflict("计划已「" + plan.getStatus().getLabel() + "」，投产项已锁定，不可变更");
        }
    }

    // ---------- 层级清单 ----------

    /** 三层级清单（需求 → 特性块 → 故事）。叶子节点不输出 {@code children} 键。 */
    public List<Map<String, Object>> itemsTree(Long planId) {
        List<ReleaseItem> all = releaseItemRepository.findByReleasePlanIdOrderByIdAsc(planId);
        Map<Long, Map<String, Object>> nodeMap = new LinkedHashMap<>();
        for (ReleaseItem item : all) {
            nodeMap.put(item.getId(), itemNode(item));
        }
        List<Map<String, Object>> roots = new ArrayList<>();
        for (ReleaseItem item : all) {
            Map<String, Object> node = nodeMap.get(item.getId());
            if (item.getParentId() != null && nodeMap.containsKey(item.getParentId())) {
                // 构建阶段仍以「父节点持可变 children 集合」聚合子节点（保证单次遍历即可成树）
                mutableChildren(nodeMap.get(item.getParentId())).add(node);
            } else {
                roots.add(node);
            }
        }
        // 返回前递归摘掉空 children：叶子（故事 / 空特性 / 空需求）不带 children 键，
        // 否则前端 AntD Table 会把行数据判定为树形数据并渲染出点开为空的「+」展开图标。
        stripEmptyChildren(roots);
        return roots;
    }

    /**
     * 取节点的可变 children 集合（构建阶段专用）。
     *
     * <p>防御性兜底：{@link #itemNode} 总会在构建阶段放入 {@code children}，此处仅为
     * 避免外部误改结构时 NPE，而不会在最终结果里留下空数组（由 {@link #stripEmptyChildren} 清理）。</p>
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> mutableChildren(Map<String, Object> node) {
        Object children = node.get("children");
        if (children instanceof List) {
            return (List<Map<String, Object>>) children;
        }
        List<Map<String, Object>> created = new ArrayList<>();
        node.put("children", created);
        return created;
    }

    /** 递归移除空的 children 数组（叶子节点保留其余字段，仅去掉 children 键）。 */
    private void stripEmptyChildren(List<Map<String, Object>> nodes) {
        for (Map<String, Object> node : nodes) {
            Object children = node.get("children");
            if (!(children instanceof List<?>) || ((List<?>) children).isEmpty()) {
                node.remove("children");
                continue;
            }
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> childList = (List<Map<String, Object>>) children;
            stripEmptyChildren(childList);
        }
    }

    /**
     * 只读取子节点（模板渲染 / 统计用）：child 键可能已被 {@link #stripEmptyChildren} 摘除。
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> childNodes(Map<String, Object> node) {
        Object children = node.get("children");
        return children instanceof List ? (List<Map<String, Object>>) children : List.of();
    }

    /**
     * 模板渲染前补齐 children：FreeMarker 模板以 {@code <#list req.children as ...>} 遍历，
     * 缺键会抛错；补齐只作用于本次导出的内存副本，不影响详情接口的返回结构。
     */
    private void fillChildrenForTemplate(List<Map<String, Object>> nodes) {
        for (Map<String, Object> node : nodes) {
            List<Map<String, Object>> children = mutableChildren(node);
            fillChildrenForTemplate(children);
        }
    }

    /**
     * 单个投产项 → 节点（构建阶段形态）。
     *
     * <p>构建阶段所有节点都挂一个可变 {@code children} 集合以便一次遍历成树；
     * 空的 {@code children} 会在 {@link #itemsTree} 返回前由 {@link #stripEmptyChildren} 摘除。</p>
     */
    private Map<String, Object> itemNode(ReleaseItem item) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", item.getId());
        node.put("itemType", item.getItemType().name());
        node.put("itemId", item.getItemId());
        node.put("itemName", item.getItemName());
        node.put("parentId", item.getParentId());
        // 牵头人展示：特性行=特性牵头人；故事行=指派人（三级回退）
        if (item.getItemType() == ItemTypeEnum.FEATURE) {
            Long leader = featureRepository.findById(item.getItemId()).map(Feature::getLeader).orElse(null);
            node.put("leaderName", userService.nameOf(leader));
        } else if (item.getItemType() == ItemTypeEnum.USER_STORY) {
            UserStory story = userStoryRepository.findById(item.getItemId()).orElse(null);
            node.put("leaderName", story == null ? "未指派" : userStoryService.resolveLeaderName(story));
        }
        node.put("children", new ArrayList<>());
        return node;
    }

    // ---------- 状态机推进 ----------

    /** 状态推进（状态列直接推进按钮）：submit/confirm/reject/release/archive/cancel。 */
    @Transactional
    public ReleasePlan advance(Long planId, String action, User operator) {
        ReleasePlan plan = getOrThrow(planId);
        ReleaseStatus from = plan.getStatus();
        ReleaseStatus to = switch (action) {
            case "submit" -> {
                if (releaseItemRepository.findByReleasePlanIdOrderByIdAsc(planId).isEmpty()) {
                    throw new BusinessException(400, "投产清单为空，请先加入投产项再提交确认");
                }
                yield ReleaseStatus.PENDING_CONFIRM;
            }
            case "confirm" -> ReleaseStatus.CONFIRMED;
            case "reject" -> ReleaseStatus.DRAFT;
            case "release" -> ReleaseStatus.RELEASED;
            case "archive" -> ReleaseStatus.ARCHIVED;
            case "cancel" -> ReleaseStatus.CANCELLED;
            default -> throw new BusinessException(400, "非法操作: " + action);
        };
        if (!from.canTransitionTo(to)) {
            throw BusinessException.conflict("非法状态流转：" + from.getLabel() + " → " + to.getLabel());
        }
        plan.setStatus(to);
        plan.setUpdatedAt(Instant.now());
        releasePlanRepository.save(plan);
        auditLogService.log(null, operator.getId(), operator.getName(), "RELEASE_PLAN_" + action.toUpperCase(),
                from.name(), to.name(), Map.of("releaseCode", plan.getReleaseCode()));
        return plan;
    }

    // ---------- 双版本 HTML 导出 ----------

    /**
     * 导出 HTML（按状态自动选版本：草稿/待确认→dev 开发确认版；已确认及之后→business 业务确认版）。
     */
    @Transactional
    public Map<String, Object> exportHtml(Long planId, String modeOverride, User operator) {
        ReleasePlan plan = getOrThrow(planId);
        String mode = (modeOverride == null || modeOverride.isBlank())
                ? plan.getStatus().exportMode() : modeOverride;
        if (!mode.equals("dev") && !mode.equals("business")) {
            throw new BusinessException(400, "非法导出版本: " + mode + "（dev/business）");
        }
        List<Map<String, Object>> tree = itemsTree(planId);
        // 统计
        int reqCount = 0;
        int featureCount = 0;
        int storyCount = 0;
        int storyPointSum = 0;
        for (Map<String, Object> r : tree) {
            reqCount++;
            for (Map<String, Object> f : childNodes(r)) {
                featureCount++;
                for (Map<String, Object> s : childNodes(f)) {
                    storyCount++;
                    UserStory story = userStoryRepository.findById((Long) s.get("itemId")).orElse(null);
                    if (story != null && story.getStoryPoint() != null) {
                        storyPointSum += story.getStoryPoint();
                    }
                }
            }
        }
        // 模板以 <#list node.children as ...> 遍历，渲染前补齐空集合（仅本次导出内存副本）
        fillChildrenForTemplate(tree);
        String html = htmlRenderer.render(plan, tree, mode, reqCount, featureCount, storyCount, storyPointSum);
        // 导出版本记录
        int version = exportRecordRepository
                .findTopByScopeTypeAndScopeIdOrderByVersionDesc("RELEASE_PLAN", planId)
                .map(r -> r.getVersion() + 1).orElse(1);
        ExportRecord record = new ExportRecord();
        record.setId(idGenerator.nextId());
        record.setScopeType("RELEASE_PLAN");
        record.setScopeId(planId);
        record.setVersion(version);
        record.setOperatorId(operator.getId());
        record.setTriggerPhase(mode);
        record.setRowCount(storyCount);
        record.setObsKey("release-exports/" + plan.getReleaseCode() + "/" + mode + "/v" + version + ".html");
        exportRecordRepository.save(record);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("mode", mode);
        result.put("modeLabel", mode.equals("dev") ? "开发确认版" : "业务确认版");
        result.put("version", version);
        result.put("html", html);
        result.put("obsKey", record.getObsKey());
        return result;
    }

    private UserStory getStoryOrThrow(Long id) {
        return userStoryRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("用户故事不存在: " + id));
    }
}
