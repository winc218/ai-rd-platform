package com.bank.aird.service;

import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 自闭环编排：通过自动 PASS；失败自动修复重试；超限 BLOCK 并落阻断记录。
 */
@SpringBootTest
@Transactional
class AutoLoopOrchestratorTest {

    @Autowired
    private AutoLoopOrchestrator orchestrator;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private ArtifactResultService artifactResultService;

    private Requirement anyRequirementWithStories() {
        return requirementRepository.findAll().stream()
                .filter(r -> !userStoryRepository.findByRequirementId(r.getId()).isEmpty())
                .findFirst().orElseThrow();
    }

    @Test
    void passWhenAllFilesQualified() {
        Requirement req = anyRequirementWithStories();
        AutoLoopOrchestrator.LoopResult result =
                orchestrator.run(req, MergedStageEnum.CODE_GEN_REVIEW, null);
        assertEquals(AutoLoopOrchestrator.Outcome.PASS, result.outcome());
        // 文件级结果已落库且全部达标
        assertTrue(artifactResultService.isStageAllPassed(req.getId(), MergedStageEnum.CODE_GEN_REVIEW));
    }

    @Test
    void blockAfterMaxRetryWhenFileNeverPasses() {
        Requirement req = anyRequirementWithStories();
        List<UserStory> stories = userStoryRepository.findByRequirementId(req.getId());
        Long blockedStoryId = stories.get(0).getId();
        AutoLoopOrchestrator.LoopResult result =
                orchestrator.run(req, MergedStageEnum.UNIT_TEST_VERIFY, List.of(blockedStoryId));
        assertEquals(AutoLoopOrchestrator.Outcome.BLOCK, result.outcome());
        assertEquals(orchestrator.resolveMaxRetry(req, MergedStageEnum.UNIT_TEST_VERIFY), result.maxRetry());
        assertNotNull(result.reason());
        assertFalse(artifactResultService.isStageAllPassed(req.getId(), MergedStageEnum.UNIT_TEST_VERIFY));
    }

    @Test
    void requirementLevelMaxRetryOverride() {
        Requirement req = anyRequirementWithStories();
        req.setAutoloopMaxRetry(5);
        assertEquals(5, orchestrator.resolveMaxRetry(req, MergedStageEnum.API_CASE_TEST));
        req.setAutoloopMaxRetry(null);
        assertTrue(orchestrator.resolveMaxRetry(req, MergedStageEnum.API_CASE_TEST) >= 1);
    }

    @Test
    void storyPassedAggregation() {
        Requirement req = anyRequirementWithStories();
        orchestrator.run(req, MergedStageEnum.API_CASE_TEST, null);
        var groups = artifactResultService.groupByStory(req.getId(), MergedStageEnum.API_CASE_TEST);
        assertFalse(groups.isEmpty());
        // 故事下所有文件 passed=true → 故事显示「达标」
        for (var group : groups) {
            assertEquals(Boolean.TRUE, group.get("storyPassed"));
            assertEquals("达标", group.get("storyStatusText"));
        }
        assertEquals(Boolean.TRUE, artifactResultService.summary(req.getId(), MergedStageEnum.API_CASE_TEST).get("allPassed"));
    }
}
