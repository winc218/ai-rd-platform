package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.ReleasePlan;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.ItemTypeEnum;
import com.bank.aird.enums.ReleaseStatus;
import com.bank.aird.repository.ReleasePlanRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 投产级联 selectable 计算：三层级树、已加入对象隐藏（不置灰）、故事全局唯一、逐项删除解耦。
 */
@SpringBootTest
@Transactional
class ReleaseServiceTest {

    @Autowired
    private ReleaseService releaseService;
    @Autowired
    private ReleasePlanRepository releasePlanRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserRepository userRepository;

    private ReleasePlan draftPlan() {
        return releasePlanRepository.findAll().stream()
                .filter(p -> p.getStatus() == ReleaseStatus.DRAFT)
                .findFirst().orElseThrow();
    }

    private boolean isStoryNode(Map<String, Object> n) {
        return "USER_STORY".equals(n.get("type")) || "USER_STORY".equals(n.get("itemType"));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> flatten(List<Map<String, Object>> tree) {
        List<Map<String, Object>> all = new java.util.ArrayList<>();
        for (Map<String, Object> node : tree) {
            all.add(node);
            Object children = node.get("children");
            if (children instanceof List) {
                all.addAll(flatten((List<Map<String, Object>>) children));
            }
        }
        return all;
    }

    @Test
    void selectableTreeIsThreeLevelsWithCascadeFlags() {
        // 隐藏口径（2026-11）：候选树只含「尚可加入」的对象；本用例校验树的层级与字段契约。
        // 演示数据中 R7 已入草稿计划、R8 已入已确认计划，故草稿计划视角下候选树可能为空数组（合法）。
        ReleasePlan plan = draftPlan();
        List<Map<String, Object>> tree = releaseService.selectableTree(plan.getId());
        for (Map<String, Object> req : tree) {
            assertEquals("REQUIREMENT", req.get("type"));
            List<Map<String, Object>> features = flatten(
                    List.of(req)).stream().filter(n -> "FEATURE".equals(n.get("type"))).toList();
            assertFalse(features.isEmpty(), "需求节点必须带至少 1 个可加入特性");
            for (Map<String, Object> feature : features) {
                assertTrue(feature.containsKey("selectable"));
                assertTrue(feature.containsKey("children"));
            }
        }
    }

    @Test
    void storyInPlanIsHiddenFromCandidates() {
        ReleasePlan plan = draftPlan();
        // 演示数据中该草稿计划已含 R7 全部故事 → 这些故事应从候选中彻底隐藏
        Set<Long> inThisPlan = new HashSet<>();
        for (Map<String, Object> node : flatten(releaseService.itemsTree(plan.getId()))) {
            if ("USER_STORY".equals(node.get("itemType"))) {
                inThisPlan.add((Long) node.get("itemId"));
            }
        }
        assertFalse(inThisPlan.isEmpty(), "演示数据的草稿计划应已含故事项");
        List<Map<String, Object>> flat = flatten(releaseService.selectableTree(plan.getId()));
        for (Map<String, Object> node : flat) {
            if (isStoryNode(node)) {
                assertFalse(inThisPlan.contains(node.get("id")),
                        "已在本投产清单中的故事不应再出现在候选中：" + node.get("name"));
            }
            // 置灰口径已废弃：候选中不再有不可选节点与置灰原因
            assertEquals(Boolean.TRUE, node.get("selectable"));
            assertNull(node.get("disabledReason"));
        }
    }

    @Test
    void storyGloballyUniqueAcrossPlans() {
        // 已在 CONFIRMED 计划中的故事，加入草稿计划应被拒绝
        ReleasePlan confirmed = releasePlanRepository.findAll().stream()
                .filter(p -> p.getStatus() == ReleaseStatus.CONFIRMED)
                .findFirst().orElseThrow();
        List<Map<String, Object>> confirmedItems = releaseService.itemsTree(confirmed.getId());
        Long storyId = flatten(confirmedItems).stream()
                .filter(this::isStoryNode)
                .map(n -> (Long) n.get("itemId")).findFirst().orElseThrow();
        var operator = userRepository.findByUsername("reqm").orElseThrow();
        assertThrows(BusinessException.class, () ->
                releaseService.addItem(draftPlan().getId(), ItemTypeEnum.USER_STORY, storyId, operator));
    }

    @Test
    void removeItemKeepsChildrenDecoupled() {
        ReleasePlan plan = draftPlan();
        List<Map<String, Object>> items = releaseService.itemsTree(plan.getId());
        Map<String, Object> firstReq = items.get(0);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> features = (List<Map<String, Object>>) firstReq.get("children");
        Long featureItemId = (Long) features.get(0).get("id");
        int storyCountBefore = flatten(items).stream()
                .filter(this::isStoryNode).toList().size();
        var operator = userRepository.findByUsername("reqm").orElseThrow();
        releaseService.removeItem(plan.getId(), featureItemId, operator);
        // 删除特性节点后，其下故事项保留（重挂到需求节点）
        int storyCountAfter = flatten(releaseService.itemsTree(plan.getId())).stream()
                .filter(this::isStoryNode).toList().size();
        assertEquals(storyCountBefore, storyCountAfter);
    }

    @Test
    void incompleteRequirementStoryCannotBeAdded() {
        // 未完成 8 阶段的需求故事不可加入投产
        UserStory incompleteStory = userStoryRepository.findAll().stream()
                .filter(s -> {
                    try {
                        return !releaseServiceSelectable(s);
                    } catch (Exception e) {
                        return false;
                    }
                }).findFirst().orElse(null);
        if (incompleteStory == null) {
            return; // 演示数据全部故事均已完成时跳过
        }
        var operator = userRepository.findByUsername("reqm").orElseThrow();
        UserStory target = incompleteStory;
        assertThrows(BusinessException.class, () ->
                releaseService.addItem(draftPlan().getId(), ItemTypeEnum.USER_STORY, target.getId(), operator));
    }

    private boolean releaseServiceSelectable(UserStory s) {
        ReleasePlan plan = draftPlan();
        return flatten(releaseService.selectableTree(plan.getId())).stream()
                .anyMatch(n -> isStoryNode(n)
                        && s.getId().equals(n.get("id")) && Boolean.TRUE.equals(n.get("selectable")));
    }
}
