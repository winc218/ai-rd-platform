package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Feature;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StoryRepoLink;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.FeatureRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StoryRepoLinkRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ④ 特性故事版本化（方案 A）+ {@code carry_key} 人工成果迁移。
 *
 * <p>三条铁律逐条断言：</p>
 * <ol>
 *   <li><b>禁止物理删除</b>：重生成后 {@code count(*)} 只增不减，旧行仍在且 {@code active=false}；</li>
 *   <li><b>人工成果必须继承</b>：手改故事点（MANUAL_ADJUSTED）、AC 澄清状态、故事-仓库关联；</li>
 *   <li><b>可回滚</b>：{@code rollback} 只切 active 标记，不写删。</li>
 * </ol>
 */
@SpringBootTest
@Transactional
class FeatureVersionServiceTest {

    @Autowired
    private FeatureVersionService featureVersionService;
    @Autowired
    private FeatureRepository featureRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private AcceptanceCriteriaRepository acRepository;
    @Autowired
    private StoryRepoLinkRepository repoLinkRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private com.bank.aird.repository.GenerationTaskRepository generationTaskRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Requirement featureStoryRequirement() {
        return requirementRepository.findAll().stream()
                .filter(r -> r.getStatus() == RequirementStatus.FEATURE_STORY_PENDING_CONFIRM)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("演示数据缺少 ④ 待确认需求"));
    }

    private User user(String username) {
        return userRepository.findByUsername(username).orElseThrow();
    }

    /** 造一条故事-仓库关联（人工指定）。 */
    private StoryRepoLink newLink(Long storyId) {
        StoryRepoLink link = new StoryRepoLink();
        link.setId(idGenerator.nextId());
        link.setUserStoryId(storyId);
        link.setRepoId(900001L);
        link.setModulePath("src/main/java/demo/account");
        link.setSource(LinkSource.MANUAL);
        link.setReason("人工确认归属模块");
        link.setHumanOverridden(Boolean.TRUE);
        link.setCreatedAt(Instant.now());
        link.setUpdatedAt(Instant.now());
        return link;
    }

    @Test
    void regenerateKeepsOldVersionAndCarriesManualWork() {
        Requirement req = featureStoryRequirement();
        List<UserStory> before = userStoryRepository.findByRequirementId(req.getId());
        assertFalse(before.isEmpty(), "演示数据应有当前版故事");
        int totalBefore = before.size();
        int maxVersionBefore = before.stream()
                .mapToInt(s -> s.getVersion() == null ? 1 : s.getVersion()).max().orElse(1);

        // ---- 造人工成果：手改故事点 + AC 澄清 + 故事-仓库关联 ----
        UserStory target = before.get(0);
        target.setStoryPoint(13);
        target.setStoryPointSource("MANUAL_ADJUSTED");
        userStoryRepository.save(target);

        List<AcceptanceCriteria> oldAcs = acRepository.findByUserStoryIdOrderByCodeAsc(target.getId());
        assertFalse(oldAcs.isEmpty(), "演示数据故事应有 AC");
        AcceptanceCriteria clarified = oldAcs.get(0);
        clarified.setStatus(AcStatus.CLARIFIED);
        clarified.setClarifiedBy(user("reqm").getId());
        clarified.setClarifiedAt(Instant.now());
        acRepository.save(clarified);
        String clarifiedContent = clarified.getContent();

        repoLinkRepository.save(newLink(target.getId()));

        // ---- 重生成（等同 ④ 打回 REGENERATE 的核心步骤） ----
        GenerationContext ctx = new GenerationContext(req.getId(), com.bank.aird.enums.MergedStageEnum.FEATURE_STORY,
                null, "故事拆分粒度过粗", 1, maxVersionBefore, null);
        int newVersion = featureVersionService.regenerate(req, ctx);
        assertEquals(maxVersionBefore + 1, newVersion);

        // ---- 铁律 1：总量只增不减，旧版保留 ----
        List<UserStory> all = userStoryRepository.findAllVersionsByRequirementId(req.getId());
        List<UserStory> activeNow = userStoryRepository.findByRequirementId(req.getId());
        // 不变量：全量 = 旧版行数 + 新版行数（没有任何一行被物理删除）
        assertEquals(totalBefore + activeNow.size(), all.size(),
                "旧版整行保留 + 新版整行新增，不得物理删除任何行");
        List<UserStory> oldRows = all.stream()
                .filter(s -> (s.getVersion() == null ? 1 : s.getVersion()) == maxVersionBefore).toList();
        assertEquals(totalBefore, oldRows.size());
        for (UserStory old : oldRows) {
            assertFalse(old.isActiveVersion(), "旧版应 active=false（不物理删除）");
            assertNotNull(old.getSupersededAt(), "旧版应记录 superseded_at");
        }

        // ---- 铁律 2：carry_key 命中 → 人工成果继承 ----
        String key = featureVersionService.carryKey(target.getTitle());
        assertNotNull(key, "标题归一化后的 carry_key 不应为空");
        UserStory carried = userStoryRepository.findByRequirementId(req.getId()).stream()
                .filter(s -> key.equals(featureVersionService.carryKey(s.getTitle())))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("新版找不到 carry_key 匹配的故事"));
        assertEquals(newVersion, carried.getVersion());
        assertEquals(13, carried.getStoryPoint(), "手改故事点应被继承");
        assertEquals("MANUAL_ADJUSTED", carried.getStoryPointSource(), "故事点来源应保持人工改过");

        List<AcceptanceCriteria> newAcs = acRepository.findByUserStoryIdOrderByCodeAsc(carried.getId());
        assertEquals(AcStatus.CLARIFIED, newAcs.get(0).getStatus(), "AC 澄清状态应按序号继承");
        assertEquals(clarifiedContent, newAcs.get(0).getContent(), "Mock 下 AC 内容不变");

        List<StoryRepoLink> movedLinks = repoLinkRepository.findByUserStoryId(carried.getId());
        assertEquals(1, movedLinks.size(), "故事-仓库关联应改指到新故事");
        assertTrue(repoLinkRepository.findByUserStoryId(target.getId()).isEmpty(),
                "旧故事的关联应已迁走，避免重复计数");
    }

    @Test
    void regenerateSupersedesFeaturesButKeepsRows() {
        Requirement req = featureStoryRequirement();
        List<Feature> before = featureRepository.findByRequirementId(req.getId());
        int totalBefore = before.size();
        int versionBefore = before.stream()
                .mapToInt(f -> f.getVersion() == null ? 1 : f.getVersion()).max().orElse(1);

        featureVersionService.regenerate(req, new GenerationContext(req.getId(),
                com.bank.aird.enums.MergedStageEnum.FEATURE_STORY, null, "重生成", 1, versionBefore, null));

        List<Feature> allVersions = featureRepository.findAllVersionsByRequirementId(req.getId());
        int activeCount = featureRepository.findByRequirementId(req.getId()).size();
        assertEquals(totalBefore + activeCount, allVersions.size(), "旧特性行不得被物理删除");
        assertTrue(activeCount > 0, "重生成后应有当前版特性");
        Feature superseded = allVersions.stream()
                .filter(f -> (f.getVersion() == null ? 1 : f.getVersion()) == versionBefore)
                .findFirst().orElseThrow();
        assertFalse(superseded.isActiveVersion());
        assertNotNull(superseded.getSupersededAt());
    }

    @Test
    void listVersionsReportsActiveAndRevisionNote() {
        Requirement req = featureStoryRequirement();
        int versionBefore = featureVersionService.listVersions(req.getId()).stream()
                .mapToInt(v -> (Integer) v.get("version")).max().orElse(1);

        // 真实链路里版本一定由某个生成任务产出：这里补一条任务单，才能断言 revisionNote
        com.bank.aird.entity.GenerationTask task = new com.bank.aird.entity.GenerationTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(req.getId());
        task.setStage(com.bank.aird.enums.MergedStageEnum.FEATURE_STORY);
        task.setTriggerType(com.bank.aird.enums.GenerationTrigger.REJECT_REGENERATE);
        task.setCreatedAt(Instant.now());
        task.setVersionFrom(versionBefore);
        generationTaskRepository.save(task);

        int newVersion = featureVersionService.regenerate(req, new GenerationContext(req.getId(),
                com.bank.aird.enums.MergedStageEnum.FEATURE_STORY, task.getId(), "版本清单用例", 2,
                versionBefore, null));
        task.markSuccess(newVersion, "第" + newVersion + "版：响应第2次打回意见");
        generationTaskRepository.save(task);

        List<Map<String, Object>> versions = featureVersionService.listVersions(req.getId());
        assertFalse(versions.isEmpty());
        Map<String, Object> latest = versions.get(0);
        assertEquals(versionBefore + 1, latest.get("version"));
        assertEquals(Boolean.TRUE, latest.get("active"));
        assertNull(latest.get("supersededAt"));
        assertNotNull(latest.get("revisionNote"), "版本清单应回显生成说明");
        assertEquals(task.getId(), latest.get("generationTaskId"));
        Map<String, Object> previous = versions.stream()
                .filter(v -> ((Integer) v.get("version")) == versionBefore).findFirst().orElseThrow();
        assertEquals(Boolean.FALSE, previous.get("active"));
        assertNotNull(previous.get("supersededAt"), "历史版本应给出被替代时间");
    }

    @Test
    void rollbackSwitchesActiveFlagWithoutDeleting() {
        Requirement req = featureStoryRequirement();
        int versionBefore = userStoryRepository.findByRequirementId(req.getId()).stream()
                .mapToInt(s -> s.getVersion() == null ? 1 : s.getVersion()).max().orElse(1);
        featureVersionService.regenerate(req, new GenerationContext(req.getId(),
                com.bank.aird.enums.MergedStageEnum.FEATURE_STORY, null, "为回滚造第二版", 1, versionBefore, null));
        int totalAfterRegenerate = userStoryRepository.findAllVersionsByRequirementId(req.getId()).size();

        int activeVersion = featureVersionService.rollback(req.getId(), versionBefore,
                user("reqm"), "第二版故事拆分不符合业务口径，回滚");

        assertEquals(versionBefore, activeVersion);
        assertEquals(totalAfterRegenerate,
                userStoryRepository.findAllVersionsByRequirementId(req.getId()).size(),
                "回滚不得删除任何行");
        List<UserStory> activeNow = userStoryRepository.findByRequirementId(req.getId());
        assertTrue(activeNow.stream().allMatch(s -> (s.getVersion() == null ? 1 : s.getVersion()) == versionBefore),
                "回滚后当前版应全部是目标版本");
    }

    @Test
    void rollbackWithoutReasonReturns400() {
        Requirement req = featureStoryRequirement();
        BusinessException e = assertThrows(BusinessException.class, () ->
                featureVersionService.rollback(req.getId(), 1, user("reqm"), " "));
        assertEquals(400, e.getCode());
    }

    @Test
    void carryKeyNormalizesTitleAndKeepsChinese() {
        assertEquals(featureVersionService.carryKey("  在线 提交-个人理财产品 "),
                featureVersionService.carryKey("在线提交个人理财产品"));
        assertNull(featureVersionService.carryKey("   "));
        assertNull(featureVersionService.carryKey(null));
    }
}
