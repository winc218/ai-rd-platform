package com.bank.aird.service;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Feature;
import com.bank.aird.entity.ReleasePlan;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.ItemTypeEnum;
import com.bank.aird.enums.ReleaseStatus;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.FeatureRepository;
import com.bank.aird.repository.ReleasePlanRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 候选树「隐藏而非置灰」口径：
 * <ol>
 *   <li>已加入本计划 / 已加入其他计划的故事<b>不出现在候选</b>（不再是置灰可见）；</li>
 *   <li><b>需求 / 特性是容器</b>：不按「父项已在本计划」隐藏，只看是否有剩余可加入的下级
 *       ——过滤后无可加入故事的特性、无可加入特性的需求才隐藏；</li>
 *   <li>过滤后整棵树为空时返回空数组（不抛错）；</li>
 *   <li>详情清单（itemsTree）的叶子节点不再输出空 {@code children}。</li>
 * </ol>
 *
 * <p><b>为何第 2 条不能退回「父项已在计划就整棵跳过」</b>：{@code ReleaseService#addItem}
 * 加入 {@code USER_STORY} 时会自动补齐父需求、父特性为投产项，若按父项跳过，
 * 加 1 个故事就会让整棵需求从候选消失，同需求下的兄弟故事再也加不进来。</p>
 *
 * <p>演示数据中 R7 已入草稿计划、R8 已入已确认计划，因此「演示数据视角」的候选树本就是空的；
 * 需要正向场景的用例统一用本类夹具 {@link #newCompletedRequirement} 现造
 * 「需求(status=COMPLETED) → 特性 → 故事」，门禁口径见 {@code PhaseGateService#isAll8StagesPassed}。</p>
 */
@SpringBootTest
@Transactional
class ReleaseCandidateFilterTest {

    @Autowired
    private ReleaseService releaseService;
    @Autowired
    private ReleasePlanRepository releasePlanRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private FeatureRepository featureRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private IdGenerator idGenerator;

    // ---------- 夹具 ----------

    /** 夹具：一条已完成需求 + 其唯一特性 + 故事列表。 */
    private record Fixture(Requirement requirement, Feature feature, List<UserStory> stories) {
    }

    private User reqm() {
        return userRepository.findByUsername("reqm").orElseThrow();
    }

    private ReleasePlan newPlan(String name) {
        return releaseService.create(name, LocalDate.now().plusDays(30), reqm());
    }

    /** 造一条「8 阶段全过」的需求（门禁口径：需求 status=COMPLETED 即视为全过）。 */
    private Fixture newCompletedRequirement(String title, int storyCount) {
        Requirement req = new Requirement();
        req.setId(idGenerator.nextId());
        req.setCode("REQ-TEST-" + req.getId());
        req.setTitle(title);
        req.setStatus(RequirementStatus.COMPLETED);
        req.setArchived(false);
        req.setP0Unclosed(0);
        req.setP1Unclosed(0);
        req.setCreatedAt(Instant.now());
        req.setUpdatedAt(Instant.now());
        requirementRepository.save(req);

        Feature feature = new Feature();
        feature.setId(idGenerator.nextId());
        feature.setCode("F-TEST-" + feature.getId());
        feature.setRequirementId(req.getId());
        feature.setName(title + " 特性");
        feature.setCreatedAt(Instant.now());
        feature.setUpdatedAt(Instant.now());
        featureRepository.save(feature);

        List<UserStory> stories = new ArrayList<>();
        for (int i = 1; i <= storyCount; i++) {
            UserStory story = new UserStory();
            story.setId(idGenerator.nextId());
            story.setCode("US-TEST-" + story.getId());
            story.setRequirementId(req.getId());
            story.setFeatureId(feature.getId());
            story.setTitle(title + " 故事" + i);
            story.setCreatedAt(Instant.now());
            story.setUpdatedAt(Instant.now());
            userStoryRepository.save(story);
            stories.add(story);
        }
        return new Fixture(req, feature, stories);
    }

    // ---------- 树遍历辅助 ----------

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> flatten(List<Map<String, Object>> tree) {
        List<Map<String, Object>> all = new ArrayList<>();
        for (Map<String, Object> node : tree) {
            all.add(node);
            Object children = node.get("children");
            if (children instanceof List) {
                all.addAll(flatten((List<Map<String, Object>>) children));
            }
        }
        return all;
    }

    /** 候选树中的全部故事 ID。 */
    private Set<Long> candidateStoryIds(Long planId) {
        return storyIdsOf(releaseService.selectableTree(planId));
    }

    private Set<Long> storyIdsOf(List<Map<String, Object>> tree) {
        Set<Long> ids = new HashSet<>();
        for (Map<String, Object> node : flatten(tree)) {
            if ("USER_STORY".equals(node.get("type"))) {
                ids.add((Long) node.get("id"));
            }
        }
        return ids;
    }

    private boolean containsNodeId(List<Map<String, Object>> tree, Long id) {
        return flatten(tree).stream().anyMatch(n -> id.equals(n.get("id")));
    }

    /** 按 id 取候选树中的节点（找不到直接失败，便于断言）。 */
    private Map<String, Object> nodeById(List<Map<String, Object>> tree, Long id) {
        return flatten(tree).stream()
                .filter(n -> id.equals(n.get("id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("候选树中缺少节点 id=" + id));
    }

    private void addStory(ReleasePlan plan, UserStory story) {
        releaseService.addItem(plan.getId(), ItemTypeEnum.USER_STORY, story.getId(), reqm());
    }

    // ---------- 用例 ----------

    @Test
    void addedStoryDisappearsFromCandidates() {
        ReleasePlan plan = newPlan("候选过滤-已加入故事");
        Fixture fx = newCompletedRequirement("候选过滤需求A", 2);
        Fixture untouched = newCompletedRequirement("候选过滤需求A2", 1);
        UserStory first = fx.stories().get(0);
        UserStory sibling = fx.stories().get(1);

        assertTrue(candidateStoryIds(plan.getId()).contains(first.getId()), "加入前该故事应出现在候选中");

        addStory(plan, first);

        List<Map<String, Object>> tree = releaseService.selectableTree(plan.getId());
        Set<Long> after = storyIdsOf(tree);
        assertFalse(after.contains(first.getId()), "已加入本计划的故事应从候选中彻底消失（不再置灰）");
        // 关键修正：加入故事会级联补齐父需求/父特性，但父项只是容器，兄弟故事还有剩余 → 需求必须仍在候选里
        assertTrue(containsNodeId(tree, fx.requirement().getId()),
                "需求下仍有未加入的兄弟故事 → 该需求应仍作为容器留在候选中（不得整棵隐藏）");
        assertTrue(containsNodeId(tree, fx.feature().getId()),
                "特性下仍有未加入的兄弟故事 → 该特性应仍作为容器留在候选中");
        assertTrue(after.contains(sibling.getId()), "同需求下未加入的兄弟故事应仍可加入");
        assertEquals(Boolean.TRUE, nodeById(tree, sibling.getId()).get("selectable"),
                "兄弟故事节点应为可选");
        // 未受影响的其它需求仍是候选
        assertTrue(after.contains(untouched.stories().get(0).getId()), "其他需求的候选不应受影响");
        assertTrue(containsNodeId(tree, untouched.requirement().getId()));
    }

    /**
     * 固化本次口径修正：需求下有 N(≥2) 个故事，只加入其中 1 个后，
     * 已加入的那个消失，但该需求与其余兄弟故事仍留在候选中。
     *
     * <p>回归目标：{@code addItem(USER_STORY)} 会级联补齐父需求/父特性为投产项，
     * 若候选树按「父项已在计划 → 整棵隐藏」过滤，就会导致兄弟故事再也加不进来。</p>
     */
    @Test
    void siblingStoriesRemainAfterOneIsAdded() {
        final int storyCount = 3;
        ReleasePlan plan = newPlan("候选过滤-兄弟故事保留");
        Fixture fx = newCompletedRequirement("候选过滤需求F", storyCount);
        UserStory added = fx.stories().get(0);
        List<UserStory> remaining = fx.stories().subList(1, storyCount);
        assertEquals(2, remaining.size(), "夹具应造出 2 个剩余的兄弟故事");

        assertEquals(storyCount, candidateStoryIds(plan.getId()).stream()
                .filter(id -> fx.stories().stream().anyMatch(s -> s.getId().equals(id))).count(),
                "加入前该需求下的全部故事都应出现在候选中");

        addStory(plan, added);

        List<Map<String, Object>> tree = releaseService.selectableTree(plan.getId());
        Set<Long> after = storyIdsOf(tree);

        // 1) 已加入的那个故事不出现
        assertFalse(after.contains(added.getId()), "已加入的故事不应再出现在候选中");
        // 2) 该需求仍然出现（作为容器）
        assertTrue(containsNodeId(tree, fx.requirement().getId()),
                "需求仍有剩余可加入故事 → 需求节点必须保留");
        assertTrue(containsNodeId(tree, fx.feature().getId()),
                "特性仍有剩余可加入故事 → 特性节点必须保留");
        // 3) 其余 N-1 个故事仍出现且 selectable=true
        for (UserStory left : remaining) {
            assertTrue(after.contains(left.getId()), "兄弟故事应仍出现在候选中：" + left.getCode());
            assertEquals(Boolean.TRUE, nodeById(tree, left.getId()).get("selectable"),
                    "兄弟故事应可选：" + left.getCode());
            assertNull(nodeById(tree, left.getId()).get("disabledReason"),
                    "兄弟故事不应带置灰原因：" + left.getCode());
        }
    }

    /**
     * 需求消失的<b>充分条件是其下全部故事都被占用</b>，而<b>不是</b>「需求本身已被加入计划」。
     *
     * <p>本用例把该需求下的每个故事都加入，级联补齐的需求项/特性项一定存在，
     * 此时需求才应消失——用于与 {@link #siblingStoriesRemainAfterOneIsAdded} 形成对照：
     * 只加 1 个故事时需求必须保留，全加完才允许消失。</p>
     */
    @Test
    void requirementVanishesWhenAllItsStoriesAreTaken() {
        ReleasePlan plan = newPlan("候选过滤-需求消失");
        Fixture fx = newCompletedRequirement("候选过滤需求B", 3);
        for (UserStory story : fx.stories()) {
            addStory(plan, story);
        }
        // 前置确认：级联补齐确实让该需求成为投产项（因此「消失」不能归因于父项未被加入）
        assertTrue(releaseService.itemsTree(plan.getId()).stream()
                        .anyMatch(n -> fx.requirement().getId().equals(n.get("itemId"))
                                && "REQUIREMENT".equals(n.get("itemType"))),
                "级联补齐应已把该需求写为投产项");

        List<Map<String, Object>> tree = releaseService.selectableTree(plan.getId());
        assertFalse(containsNodeId(tree, fx.requirement().getId()),
                "需求下所有故事均已加入 → 该需求节点应消失");
        assertFalse(containsNodeId(tree, fx.feature().getId()),
                "特性下所有故事均已加入 → 该特性节点应消失");
        assertTrue(storyIdsOf(tree).stream().noneMatch(id ->
                fx.stories().stream().anyMatch(s -> s.getId().equals(id))));
    }

    @Test
    void emptyCandidatesReturnEmptyListWithoutError() {
        ReleasePlan plan = newPlan("候选过滤-空候选");
        Fixture fx = newCompletedRequirement("候选过滤需求C", 1);
        // 只把夹具需求的故事加入，剩余候选（演示数据视角通常为空）逐个加入，直到候选清空
        addStory(plan, fx.stories().get(0));
        for (Long storyId : candidateStoryIds(plan.getId())) {
            releaseService.addItem(plan.getId(), ItemTypeEnum.USER_STORY, storyId, reqm());
        }
        List<Map<String, Object>> tree = assertDoesNotThrow(
                () -> releaseService.selectableTree(plan.getId()), "空候选不应抛错");
        assertNotNull(tree);
        assertEquals(List.of(), tree, "无可加入对象时应返回空数组");
        // 详情接口同样不受影响（空清单）
        ReleasePlan emptyPlan = releaseService.create("候选过滤-空清单",
                LocalDate.now().plusDays(31), reqm());
        assertEquals(List.of(), releaseService.itemsTree(emptyPlan.getId()));
    }

    @Test
    void candidatesCarryNoDisabledMarker() {
        ReleasePlan plan = newPlan("候选过滤-无置灰项");
        newCompletedRequirement("候选过滤需求D", 1);
        for (Map<String, Object> node : flatten(releaseService.selectableTree(plan.getId()))) {
            assertEquals(Boolean.TRUE, node.get("selectable"), "候选中不应再有不可选节点：" + node.get("name"));
            assertNull(node.get("disabledReason"), "候选中不应再出现置灰原因：" + node.get("name"));
        }
    }

    @Test
    void storiesInOtherPlansAreFilteredOut() {
        // 演示数据：已确认计划里的故事属于「已加入其他计划」，全新计划视角下必须全部不可见
        ReleasePlan confirmed = releasePlanRepository.findAll().stream()
                .filter(p -> p.getStatus() == ReleaseStatus.CONFIRMED)
                .findFirst().orElseThrow(() -> new IllegalStateException("演示数据缺少已确认投产计划"));
        Set<Long> takenStoryIds = new HashSet<>();
        for (Map<String, Object> node : flatten(releaseService.itemsTree(confirmed.getId()))) {
            if ("USER_STORY".equals(node.get("itemType"))) {
                takenStoryIds.add((Long) node.get("itemId"));
            }
        }
        assertFalse(takenStoryIds.isEmpty(), "演示数据的已确认计划应含故事");

        ReleasePlan fresh = newPlan("候选过滤-其他计划占用");
        Set<Long> candidates = candidateStoryIds(fresh.getId());
        for (Long takenId : takenStoryIds) {
            assertFalse(candidates.contains(takenId),
                    "已加入其他投产计划的故事不应出现在候选中：" + takenId);
        }
    }

    @Test
    void leafNodesInItemsTreeHaveNoChildrenKey() {
        ReleasePlan plan = newPlan("候选过滤-叶子无 children");
        Fixture fx = newCompletedRequirement("候选过滤需求E", 2);
        releaseService.addItem(plan.getId(), ItemTypeEnum.REQUIREMENT, fx.requirement().getId(), reqm());

        List<Map<String, Object>> items = releaseService.itemsTree(plan.getId());
        assertEquals(1, items.size(), "按需求加入应产生 1 个需求节点");
        Map<String, Object> reqNode = items.get(0);
        assertTrue(reqNode.containsKey("children"), "需求节点应带特性子级");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> features = (List<Map<String, Object>>) reqNode.get("children");
        assertEquals(1, features.size());
        Map<String, Object> featureNode = features.get(0);
        assertTrue(featureNode.containsKey("children"), "特性节点应带故事子级");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> stories = (List<Map<String, Object>>) featureNode.get("children");
        assertEquals(2, stories.size());
        for (Map<String, Object> storyNode : stories) {
            assertFalse(storyNode.containsKey("children"),
                    "故事是叶子节点，不应输出空 children（否则前端表格会出现无效展开图标）");
        }
    }

    @Test
    void demoPlanItemsTreeLeavesHaveNoChildrenKey() {
        // 演示数据回归：草稿计划的既有清单里，所有故事行同样不带 children
        ReleasePlan draft = releasePlanRepository.findAll().stream()
                .filter(p -> p.getStatus() == ReleaseStatus.DRAFT)
                .findFirst().orElseThrow(() -> new IllegalStateException("演示数据缺少草稿投产计划"));
        List<Map<String, Object>> items = releaseService.itemsTree(draft.getId());
        assertFalse(items.isEmpty(), "演示数据的草稿计划应已有清单");
        for (Map<String, Object> node : flatten(items)) {
            if ("USER_STORY".equals(node.get("itemType"))) {
                assertFalse(node.containsKey("children"),
                        "故事叶子节点不应带 children：" + node.get("itemName"));
            }
        }
    }
}
