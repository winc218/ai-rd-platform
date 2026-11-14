package com.bank.aird.service;

import com.bank.aird.entity.ArtifactResult;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.ArtifactResultRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>空 fileName 必须被跳过，不能撞数据库非空约束</b>（v1.2 第六个坑）。
 *
 * <p><b>为什么是真事故不是洁癖</b>：{@code V1__init.sql:372}
 * {@code file_name VARCHAR(256) NOT NULL}，{@code :379} 唯一键
 * {@code uk_artifact(requirement_id, stage, user_story_id, file_name)}。
 * 模型若没给 {@code fileName}，{@code upsertAll} 里的
 * {@code findByRequirementIdAndStageAndUserStoryIdAndFileName(..., null)}
 * 之后 {@code save()} 直接违反非空约束，用户看到 500。
 * 归一化（{@code fileName} → {@code path} → {@code unknown-<idx>}）已在适配层做，
 * 但服务层仍要有自己的兜底：<b>跳过该条 + WARN</b>，而不是让整个阶段炸掉。</p>
 */
@SpringBootTest
@Transactional
class ArtifactResultServiceFileNameGuardTest {

    @Autowired
    private ArtifactResultService artifactResultService;
    @Autowired
    private ArtifactResultRepository artifactResultRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;

    private UserStory anyStory() {
        Requirement req = requirementRepository.findAll().stream()
                .filter(r -> !userStoryRepository.findByRequirementId(r.getId()).isEmpty())
                .findFirst().orElseThrow();
        return userStoryRepository.findByRequirementId(req.getId()).get(0);
    }

    private Map<String, Object> file(String fileName, boolean passed) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (fileName != null) {
            m.put("fileName", fileName);
        }
        m.put("passed", passed);
        m.put("detailText", "x");
        return m;
    }

    @Test
    void skipsEntryWithNullFileNameInsteadOfFailing() {
        UserStory story = anyStory();
        List<Map<String, Object>> fileResults = List.of(
                file("KeepMe.java", true),
                file(null, true));          // ← 缺 fileName

        // 关键：不抛异常（旧实现在这里会因 file_name NOT NULL 抛 500）
        artifactResultService.upsertAll(story.getRequirementId(), MergedStageEnum.CODE_GEN_REVIEW,
                story.getId(), fileResults, 0);

        List<ArtifactResult> saved = artifactResultRepository
                .findByRequirementIdAndStageAndUserStoryIdAndFileName(
                        story.getRequirementId(), MergedStageEnum.CODE_GEN_REVIEW, story.getId(), "KeepMe.java")
                .stream().toList();
        assertEquals(1, saved.size(), "有 fileName 的那条必须落库");
    }

    @Test
    void skipsEntryWithBlankFileName() {
        UserStory story = anyStory();
        List<Map<String, Object>> fileResults = List.of(
                file("   ", true),          // ← 空白串也算缺失
                file("", true));

        artifactResultService.upsertAll(story.getRequirementId(), MergedStageEnum.CODE_GEN_REVIEW,
                story.getId(), fileResults, 0);

        List<ArtifactResult> all = artifactResultRepository
                .findByRequirementIdAndStage(story.getRequirementId(), MergedStageEnum.CODE_GEN_REVIEW)
                .stream().filter(a -> a.getUserStoryId().equals(story.getId())).toList();
        assertTrue(all.stream().noneMatch(a -> a.getFileName() == null || a.getFileName().isBlank()),
                "空白 fileName 一条都不能落库");
    }

    @Test
    void skipsNullElementButKeepsOthers() {
        UserStory story = anyStory();
        List<Map<String, Object>> fileResults = new java.util.ArrayList<>();
        fileResults.add(null);              // ← 干脆是个 null 元素
        fileResults.add(file("Good.java", true));

        artifactResultService.upsertAll(story.getRequirementId(), MergedStageEnum.CODE_GEN_REVIEW,
                story.getId(), fileResults, 0);

        assertTrue(artifactResultRepository
                .findByRequirementIdAndStageAndUserStoryIdAndFileName(story.getRequirementId(),
                        MergedStageEnum.CODE_GEN_REVIEW, story.getId(), "Good.java").isPresent(),
                "null 元素不能中断整批写入");
    }

    @Test
    void trimsFileNameBeforeUse() {
        UserStory story = anyStory();
        artifactResultService.upsertAll(story.getRequirementId(), MergedStageEnum.CODE_GEN_REVIEW,
                story.getId(), List.of(file("  Trimmed.java  ", true)), 0);

        assertTrue(artifactResultRepository
                .findByRequirementIdAndStageAndUserStoryIdAndFileName(story.getRequirementId(),
                        MergedStageEnum.CODE_GEN_REVIEW, story.getId(), "Trimmed.java").isPresent(),
                "落库前必须 trim，否则会因空白产生重复行");
    }
}
