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
                .findHistoryDesc(storyId);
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
                .findHistoryDesc(storyId);
        assertEquals(2, history.size());
        assertEquals(a.getId(), history.get(0).getFromSprintId());
        assertEquals(b.getId(), history.get(0).getToSprintId());
    }

    /**
     * <b>排序确定性回归（v1.2 修复）</b>：两条留痕的 {@code operateTime} <b>完全相等</b>时，
     * 最新一条仍必须在最前。
     *
     * <p>这是以前全量会偶发红灯的根因：只按 {@code operateTime DESC} 排序时，时间相等行的顺序
     * 由数据库决定，{@code history.get(0)} 可能取到旧记录（表现为 {@code fromSprintId=null}）。
     * 修复方式 = 查询增加 {@code id DESC} 二级键。本用例把两条时间<b>强设为相等</b>，
     * 因此与"两次调用是否跨毫秒"无关，是确定性的回归防线（不是靠掐时间碰运气）。</p>
     */
    @Test
    void historyOrderIsDeterministicWhenOperateTimeEqual() {
        List<Sprint> sprints = twoSprints();
        Sprint a = sprints.get(0);
        Sprint b = sprints.get(1);
        Long storyId = backlogStory().getId();

        // 同一时间戳，强制制造「时间相等」这一最坏情况
        java.time.Instant sameMoment = java.time.Instant.now();

        StorySprintHistory first = new StorySprintHistory();
        first.setId(900000000000001L);
        first.setUserStoryId(storyId);
        first.setToSprintId(a.getId());
        first.setFromSprintId(null);
        first.setOperatorName("reqm");
        first.setOperateTime(sameMoment);
        historyRepository.save(first);

        StorySprintHistory second = new StorySprintHistory();
        second.setId(900000000000002L);
        second.setUserStoryId(storyId);
        second.setToSprintId(b.getId());
        second.setFromSprintId(a.getId());
        second.setOperatorName("reqm");
        second.setOperateTime(sameMoment);   // 与 first 完全相同
        historyRepository.save(second);

        List<StorySprintHistory> history = historyRepository.findHistoryDesc(storyId);

        assertEquals(2, history.size());
        assertEquals(second.getId(), history.get(0).getId(),
                "时间相等时必须按 id 倒序：后写入的（id 大）在最前");
        assertEquals(a.getId(), history.get(0).getFromSprintId());
        assertEquals(b.getId(), history.get(0).getToSprintId());
        assertNull(history.get(1).getFromSprintId(), "第一条仍是首次挂载");
    }

    /** 生产查询入口（{@code SprintService.storyHistory}）同样必须顺序确定。 */
    @Test
    void storyHistoryServiceUsesDeterministicOrder() {
        List<Sprint> sprints = twoSprints();
        Sprint a = sprints.get(0);
        Sprint b = sprints.get(1);
        Long storyId = backlogStory().getId();

        sprintService.assignStory(storyId, a.getId(), reqm(), "拉入A");
        sprintService.assignStory(storyId, b.getId(), reqm(), "迁移到B");

        List<StorySprintHistory> history = sprintService.storyHistory(storyId);
        assertEquals(2, history.size());
        assertEquals(a.getId(), history.get(0).getFromSprintId(),
                "服务层返回的最新一条必须是迁移记录（from=A），不能是首次挂载");
        assertEquals(b.getId(), history.get(0).getToSprintId());
    }

    @Test
    void backlogAssignSkipsStoriesAlreadyInSprint() {        List<Sprint> sprints = twoSprints();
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
