package com.bank.aird.service;

import com.bank.aird.entity.Sprint;
import com.bank.aird.entity.StorySprintHistory;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.repository.SprintRepository;
import com.bank.aird.repository.StorySprintHistoryRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 迭代规则：Backlog=未入迭代故事；添加/迁移留痕（StorySprintHistory）；
 * 一个故事同时只属于一个迭代。
 */
@SpringBootTest
@Transactional
class SprintServiceTest {

    @Autowired
    private SprintService sprintService;
    @Autowired
    private BacklogService backlogService;
    @Autowired
    private SprintRepository sprintRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private StorySprintHistoryRepository historyRepository;
    @Autowired
    private UserRepository userRepository;

    private User reqm() {
        return userRepository.findByUsername("reqm").orElseThrow();
    }

    private UserStory backlogStory() {
        return userStoryRepository.findBySprintIdIsNull().stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("演示数据缺少 Backlog 故事"));
    }

    private List<Sprint> twoSprints() {
        List<Sprint> sprints = sprintRepository.findAll();
        assertTrue(sprints.size() >= 2, "演示数据应至少包含 2 个迭代");
        return sprints;
    }

    @Test
    void backlogContainsOnlyStoriesWithoutSprint() {
        List<Map<String, Object>> backlog = backlogService.list(null);
        assertFalse(backlog.isEmpty());
        for (Map<String, Object> card : backlog) {
            Object sprintId = card.get("sprintId");
            assertNull(sprintId, "Backlog 故事不应属于任何迭代");
        }
    }

    @Test
    void assignFromBacklogRemovesFromBacklogAndLeavesTrace() {
        Sprint sprint = twoSprints().get(0);
        UserStory story = backlogStory();
        Long storyId = story.getId();
        assertTrue(backlogService.list(null).stream()
                .anyMatch(c -> storyId.equals(c.get("storyId"))));

        List<String> failures = sprintService.assignStoriesFromBacklog(
                sprint.getId(), List.of(storyId), reqm());
        assertTrue(failures.isEmpty(), "Backlog 拉入不应失败：" + failures);

        // 已出 Backlog
        assertFalse(backlogService.list(null).stream()
                .anyMatch(c -> storyId.equals(c.get("storyId"))));
        assertEquals(sprint.getId(), userStoryRepository.findById(storyId).orElseThrow().getSprintId());
        // 留痕
        List<StorySprintHistory> history = historyRepository
                .findByUserStoryIdOrderByOperateTimeDesc(storyId);
        assertFalse(history.isEmpty());
        assertEquals(sprint.getId(), history.get(0).getToSprintId());
        assertNull(history.get(0).getFromSprintId(), "首次挂载 fromSprintId 应为空");
        assertNotNull(history.get(0).getOperatorName());
        assertNotNull(history.get(0).getOperateTime());
    }

    @Test
    void storyBelongsToOnlyOneSprintAtATime() {
        List<Sprint> sprints = twoSprints();
        Sprint a = sprints.get(0);
        Sprint b = sprints.get(1);
        UserStory story = backlogStory();
        Long storyId = story.getId();

        sprintService.assignStory(storyId, a.getId(), reqm(), "拉入迭代A");
        sprintService.assignStory(storyId, b.getId(), reqm(), "迁移到迭代B");

        UserStory moved = userStoryRepository.findById(storyId).orElseThrow();
        // 同一时刻只属于一个迭代
        assertEquals(b.getId(), moved.getSprintId());
        assertTrue(userStoryRepository.findBySprintId(a.getId()).stream()
                .noneMatch(s -> s.getId().equals(storyId)), "迁移后不应再属于迭代A");
        // 迁移留痕 from=A to=B
        List<StorySprintHistory> history = historyRepository
                .findByUserStoryIdOrderByOperateTimeDesc(storyId);
        assertEquals(2, history.size());
        assertEquals(a.getId(), history.get(0).getFromSprintId());
        assertEquals(b.getId(), history.get(0).getToSprintId());
    }

    @Test
    void backlogAssignSkipsStoriesAlreadyInSprint() {
        List<Sprint> sprints = twoSprints();
        Sprint a = sprints.get(0);
        UserStory story = backlogStory();
        Long storyId = story.getId();
        sprintService.assignStory(storyId, a.getId(), reqm(), "拉入迭代A");
        // 已在迭代中的故事不能通过 Backlog 通道重复拉入
        List<String> failures = sprintService.assignStoriesFromBacklog(
                sprints.get(1).getId(), List.of(storyId), reqm());
        assertEquals(1, failures.size());
        assertTrue(failures.get(0).contains("已属于其他迭代"));
        // 仍属于迭代A（未被抢占）
        assertEquals(a.getId(), userStoryRepository.findById(storyId).orElseThrow().getSprintId());
    }
}
