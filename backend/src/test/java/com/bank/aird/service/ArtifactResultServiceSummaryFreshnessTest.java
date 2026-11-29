package com.bank.aird.service;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.ArtifactResult;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.ArtifactResultRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * <b>「达标 7/7」必须带上"这是什么时候记的"</b>（2026-11-29 真机抓到的 D7）。
 *
 * <p><b>为什么是真事故</b>：⑤ 面板把「达标故事 N/M · 阶段结论 全部达标」顶在标题下面，
 * 读的人默认它是"这次的结果"。真机上有一条停在「待确认改动计划」、产物零行、分支都没建的任务，
 * 面板仍写着 7/7 全部达标——那些行是**上一次**执行留下的，界面上没有一个字说明。
 * 不标时间的"达标"就是在替旧结果背书。</p>
 *
 * <p>所以 {@code summary()} 必须给出 {@code lastUpdatedAt}，并且口径要与面板显示完全一致：
 * 只看当前版本故事（{@code active=false} 的历史版本既不上屏，也不该影响"最近一次"的时间）。</p>
 */
@SpringBootTest
@Transactional
class ArtifactResultServiceSummaryFreshnessTest {

    private static final MergedStageEnum STAGE = MergedStageEnum.CODE_GEN_REVIEW;

    @Autowired
    private ArtifactResultService artifactResultService;
    @Autowired
    private ArtifactResultRepository artifactResultRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private IdGenerator idGenerator;

    /** 找一条当前版本、且该阶段确实有产物的故事，并把该需求的旧产物清干净，保证断言不受演示数据干扰。 */
    private UserStory storyWithArtifacts() {
        UserStory story = userStoryRepository.findAll().stream()
                .filter(UserStory::isActiveVersion)
                .filter(s -> !artifactResultRepository.findByRequirementIdAndStage(s.getRequirementId(), STAGE).isEmpty())
                .findFirst().orElseThrow();
        artifactResultRepository.deleteAll(
                artifactResultRepository.findByRequirementIdAndStage(story.getRequirementId(), STAGE));
        return story;
    }

    private void upsert(UserStory story, String fileName, boolean passed) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fileName", fileName);
        m.put("passed", passed);
        m.put("detailText", "x");
        artifactResultService.upsertAll(story.getRequirementId(), STAGE, story.getId(), List.of(m), 0);
    }

    /** 把某一行的记录时间改成指定值（upsert 只会写 now，测"最新一次"必须能造出先后）。 */
    private void touch(UserStory story, String fileName, Instant at) {
        ArtifactResult row = artifactResultRepository
                .findByRequirementIdAndStageAndUserStoryIdAndFileName(
                        story.getRequirementId(), STAGE, story.getId(), fileName)
                .orElseThrow();
        row.setUpdatedAt(at);
        artifactResultRepository.save(row);
    }

    @Test
    void lastUpdatedAtIsTheNewestRowThePanelShows() {
        UserStory story = storyWithArtifacts();
        Instant older = Instant.now().minus(3, ChronoUnit.DAYS);
        Instant newer = Instant.now().minus(1, ChronoUnit.HOURS);

        upsert(story, "Older.java", true);
        touch(story, "Older.java", older);
        upsert(story, "Newer.java", true);
        touch(story, "Newer.java", newer);

        Map<String, Object> summary = artifactResultService.summary(story.getRequirementId(), STAGE);

        assertEquals(1, summary.get("totalStories"), "两个文件挂在同一个故事上，只算一个达标故事");
        assertEquals(Boolean.TRUE, summary.get("allPassed"));
        assertNotNull(summary.get("lastUpdatedAt"), "有产物就必须给出记录时间，否则前端无从标注");
        assertEquals(newer, Instant.parse((String) summary.get("lastUpdatedAt")),
                "取的是最新一行的记录时间，不是最早那行");
    }

    @Test
    void archivedStoryDoesNotMoveTheTimestamp() {
        UserStory active = storyWithArtifacts();
        Instant activeAt = Instant.now().minus(5, ChronoUnit.DAYS);
        upsert(active, "Active.java", true);
        touch(active, "Active.java", activeAt);

        // ④ 重生成后的旧版故事：active=false，但产物更新（时间更近）
        UserStory archived = new UserStory();
        archived.setId(idGenerator.nextId());
        archived.setCode("US-ARCHIVED-" + archived.getId());
        archived.setRequirementId(active.getRequirementId());
        archived.setTitle("旧版故事（已被取代）");
        archived.setVersion(1);
        archived.setActive(false);
        archived.setSupersededAt(Instant.now());
        userStoryRepository.save(archived);

        ArtifactResult stale = new ArtifactResult();
        stale.setId(idGenerator.nextId());
        stale.setRequirementId(active.getRequirementId());
        stale.setStage(STAGE);
        stale.setUserStoryId(archived.getId());
        stale.setFileName("Stale.java");
        stale.setPassed(true);
        stale.setUpdatedAt(Instant.now());
        artifactResultRepository.save(stale);

        Map<String, Object> summary = artifactResultService.summary(active.getRequirementId(), STAGE);

        assertEquals(activeAt, Instant.parse((String) summary.get("lastUpdatedAt")),
                "历史版本故事既不上屏，也不能把'最近一次'的时间往后推——否则面板会显示一个它没展示过的时刻");
        assertEquals(1, summary.get("totalStories"), "历史版本不算进达标故事数");
    }

    @Test
    void noArtifactsMeansNoTimestamp() {
        UserStory story = storyWithArtifacts();

        Map<String, Object> summary = artifactResultService.summary(story.getRequirementId(), STAGE);

        assertNull(summary.get("lastUpdatedAt"), "一行产物都没有时不许编一个时间出来");
        assertEquals(0, summary.get("totalStories"));
        assertEquals(Boolean.FALSE, summary.get("allPassed"));
    }
}
