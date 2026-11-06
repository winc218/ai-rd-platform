package com.bank.aird.service.repo;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.InferResultVO;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.dto.repo.RepoLinkVO;
import com.bank.aird.dto.repo.RepoModuleRequest;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.StoryRepoLink;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.SourceEnum;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StoryRepoLinkRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 需求/故事↔仓库范围解析：AI 推测（≥阈值落库 / 低于阈值仅建议）/ 人工指定 / 覆盖留痕 / 确认卡点门禁。
 */
@SpringBootTest
@Transactional
class RepoScopeResolverTest {

    @Autowired
    private RepoScopeResolver resolver;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RepoModuleService repoModuleService;
    @Autowired
    private RepoProfileGenerator profileGenerator;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private StoryRepoLinkRepository storyRepoLinkRepository;
    @Autowired
    private IdGenerator idGenerator;

    /** 建仓库 + 模块 + 已确认档案（参与推测的前提）。 */
    private Repo confirmedRepo(String key, String responsibility, String moduleName, String modulePath,
                               String moduleResp) {
        Repo repo = repoService.create(new RepoCreateRequest(responsibility, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", responsibility,
                "Java17", RepoType.BACKEND, "TOKEN", null, null));
        if (modulePath != null) {
            repoModuleService.create(repo.getId(),
                    new RepoModuleRequest(modulePath, moduleName, moduleResp, null, null, 0));
        }
        var draft = profileGenerator.generateDraft(repo.getId());
        profileGenerator.confirm(repo.getId(), draft.getId(), null, 1L);
        return repo;
    }

    private Requirement newRequirement(String title) {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-SCOPE-" + r.getId());
        r.setTitle(title);
        r.setStatus(RequirementStatus.PENDING_REVIEW);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    private UserStory newStory(Long requirementId, String title) {
        UserStory s = new UserStory();
        s.setId(idGenerator.nextId());
        s.setCode("US-SCOPE-" + s.getId());
        s.setRequirementId(requirementId);
        s.setTitle(title);
        s.setSource(SourceEnum.AI_GENERATED);
        s.setCreatedAt(Instant.now());
        s.setUpdatedAt(Instant.now());
        return userStoryRepository.save(s);
    }

    @Test
    void inferPersistsHighConfidenceAndOnlySuggestsLowConfidence() {
        confirmedRepo("order-backend", "订单支付服务", "支付模块", "order/pay", "订单支付处理");
        confirmedRepo("order-weak", "订单服务", null, null, null);
        Requirement req = newRequirement("订单支付服务优化");

        InferResultVO result = resolver.inferForRequirement(req.getId(), 1L);

        assertEquals(2, result.candidateCount());
        assertEquals(1, result.persisted().size());
        assertEquals("order-backend", result.persisted().get(0).repoKey());
        assertEquals(LinkSource.AI.name(), result.persisted().get(0).source());
        assertTrue(result.persisted().get(0).confidence().doubleValue() >= 0.5);

        assertEquals(1, result.suggestions().size());
        assertEquals("order-weak", result.suggestions().get(0).repoKey());
        // 低置信度不落库：仅 1 条 AI 关联
        assertEquals(1, reqRepoLinkRepository.findByRequirementId(req.getId()).size());
    }

    @Test
    void manualAddOverrideAndRemove() {
        Repo a = confirmedRepo("ovr-a", "订单支付服务", "支付模块", "order/pay", "订单支付处理");
        Repo b = confirmedRepo("ovr-b", "结算服务", "结算模块", "order/settle", "结算处理");
        Requirement req = newRequirement("订单支付服务优化");

        // AI 推测落库到 a
        resolver.inferForRequirement(req.getId(), 1L);
        ReqRepoLink aiLink = reqRepoLinkRepository.findByRequirementIdAndRepoId(req.getId(), a.getId())
                .orElseThrow();
        assertFalse(aiLink.getHumanOverridden());
        assertEquals(LinkSource.AI, aiLink.getSource());

        // 人工覆盖 a → b（保留 AI 原建议快照；b 此前无关联，不冲突）
        RepoLinkVO overridden = resolver.overrideLink(aiLink.getId(), b.getId(), null, 9L);
        assertEquals(b.getId(), overridden.repoId());
        assertTrue(overridden.humanOverridden());
        assertEquals(LinkSource.MANUAL.name(), overridden.source());
        assertNotNull(overridden.aiSuggestedRepoJson());
        assertTrue(overridden.aiSuggestedRepoJson().contains(String.valueOf(a.getId())));
        assertTrue(overridden.aiSuggestedRepoJson().contains("AI"));

        // 人工指定（a 现无关联，可新增）
        ReqRepoLink manual = resolver.addManualReqLink(req.getId(), a.getId(), "人工指定订单", 9L);
        assertEquals(LinkSource.MANUAL, manual.getSource());
        assertTrue(manual.getHumanOverridden());

        // 移除人工关联
        long before = reqRepoLinkRepository.countByRequirementId(req.getId());
        resolver.removeReqLink(req.getId(), manual.getId());
        assertEquals(before - 1, reqRepoLinkRepository.countByRequirementId(req.getId()));
    }

    @Test
    void linkConfirmGateRequiresNonEmpty() {
        confirmedRepo("gate-repo", "订单支付服务", "支付模块", "order/pay", "订单支付处理");
        Requirement req = newRequirement("订单支付服务优化");

        assertFalse(resolver.hasLinks(req.getId()));
        assertThrows(BusinessException.class, () -> resolver.assertReadyForCodeGen(req.getId()));
        assertThrows(BusinessException.class, () -> resolver.confirmLinks(req.getId(), 1L, "管理员"));

        resolver.inferForRequirement(req.getId(), 1L);
        assertTrue(resolver.hasLinks(req.getId()));
        resolver.assertReadyForCodeGen(req.getId());
        assertEquals(1, resolver.confirmLinks(req.getId(), 1L, "管理员"));

        List<java.util.Map<String, Object>> audit = resolver.auditReqLinks(req.getId());
        assertEquals(1, audit.size());
        assertEquals("订单支付服务", audit.get(0).get("repoName"));
        assertEquals("AI", audit.get(0).get("source"));
        assertEquals("gate-repo", resolver.listReqLinks(req.getId()).get(0).repoKey());
    }

    @Test
    void inferForStoryPersistsModuleLevel() {
        confirmedRepo("story-repo", "订单支付服务", "支付模块", "order/pay", "订单支付处理");
        Requirement req = newRequirement("订单支付服务优化");
        UserStory story = newStory(req.getId(), "订单支付流程处理");

        InferResultVO result = resolver.inferForStory(story.getId(), 1L);
        assertEquals(1, result.persisted().size());
        RepoLinkVO vo = result.persisted().get(0);
        assertEquals("story-repo", vo.repoKey());
        assertEquals("order/pay", vo.modulePath());

        List<StoryRepoLink> links = storyRepoLinkRepository.findByUserStoryId(story.getId());
        assertEquals(1, links.size());
        assertEquals("order/pay", links.get(0).getModulePath());
    }
}
