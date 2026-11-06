package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.ReleasePlan;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.ItemTypeEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 级联 selectable 规则（2026-11 口径：隐藏而非置灰）：故事=通过全部阶段且未加入任一计划；
 * 特性=≥1 可加入故事；需求=≥1 可加入特性；归档/未完成需求整棵隐藏。
 */
@SpringBootTest
@Transactional
class ReleaseCascadeRequirementTest {

    @Autowired
    private ReleaseService releaseService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserRepository userRepository;

    private User reqm() {
        return userRepository.findByUsername("reqm").orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> findReqNode(List<Map<String, Object>> tree, Long reqId) {
        return tree.stream().filter(n -> reqId.equals(n.get("id"))).findFirst().orElse(null);
    }

    /** 压平任意层级的节点列表。 */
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
    void archivedRequirementIsHidden() {
        ReleasePlan plan = releaseService.create("级联测试-归档隐藏", LocalDate.now().plusDays(30), reqm());
        List<Map<String, Object>> tree = releaseService.selectableTree(plan.getId());
        List<Requirement> archived = requirementRepository.findByArchived(true);
        assertFalse(archived.isEmpty(), "演示数据应包含已归档需求");
        for (Requirement r : archived) {
            assertNull(findReqNode(tree, r.getId()), "已归档需求不应出现在候选树：" + r.getCode());
        }
    }

    @Test
    void incompleteRequirementIsHidden() {
        ReleasePlan plan = releaseService.create("级联测试-未完成隐藏", LocalDate.now().plusDays(30), reqm());
        List<Map<String, Object>> tree = releaseService.selectableTree(plan.getId());
        for (Requirement r : requirementRepository.findByArchived(false)) {
            if (r.getStatus() != RequirementStatus.COMPLETED) {
                assertNull(findReqNode(tree, r.getId()),
                        "未完成 8 阶段的需求不应出现在候选树：" + r.getCode());
            }
        }
    }

    @Test
    void requirementHiddenWhenAllItsStoriesAreTaken() {
        // 场景：需求全部故事均已加入投产（本计划/其他计划）→ 该需求整棵从候选隐藏（不再置灰可见）
        Requirement target = requirementRepository.findByArchived(false).stream()
                .filter(r -> r.getStatus() == RequirementStatus.COMPLETED)
                .filter(r -> !userStoryRepository.findByRequirementId(r.getId()).isEmpty())
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("演示数据缺少已完成需求"));
        User operator = reqm();
        // P1：把该需求所有故事逐个加入（已在其他计划的跳过）
        ReleasePlan p1 = releaseService.create("级联测试-P1", LocalDate.now().plusDays(30), operator);
        for (UserStory story : userStoryRepository.findByRequirementId(target.getId())) {
            try {
                releaseService.addItem(p1.getId(), ItemTypeEnum.USER_STORY, story.getId(), operator);
            } catch (BusinessException ignored) {
                // 已加入其他计划的故事：本场景同样满足「全局唯一被占用」
            }
        }
        // P2：全新计划视角下，该需求及其特性/故事均已无可加入对象 → 整棵隐藏
        ReleasePlan p2 = releaseService.create("级联测试-P2", LocalDate.now().plusDays(60), operator);
        List<Map<String, Object>> tree = releaseService.selectableTree(p2.getId());
        assertNull(findReqNode(tree, target.getId()), "全部故事被占用的需求应整棵隐藏（不再置灰展示）");
        List<Long> storyIds = new java.util.ArrayList<>();
        for (UserStory s : userStoryRepository.findByRequirementId(target.getId())) {
            storyIds.add(s.getId());
        }
        for (Map<String, Object> node : flatten(tree)) {
            assertFalse("USER_STORY".equals(node.get("type")) && storyIds.contains(node.get("id")),
                    "已加入投产的故事不应出现在候选中：" + node.get("name"));
        }
        // 隐藏口径下候选中不再有置灰标记
        for (Map<String, Object> node : flatten(tree)) {
            assertEquals(Boolean.TRUE, node.get("selectable"));
            assertNull(node.get("disabledReason"));
        }
    }
}
