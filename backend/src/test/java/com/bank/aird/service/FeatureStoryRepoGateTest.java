package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.ArtifactResultRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.repo.RepoScopeResolver;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ④ 特性与故事确认前的「涉及仓库」前置门禁（缺陷修复回归用例）。
 *
 * <p>验证三点：</p>
 * <ol>
 *   <li>仓库为 0 时确认 → 409，提示指向「仓库与交付设定」；</li>
 *   <li>阻断时需求状态<b>不前进</b>（仍是 ④ 待确认，可重试），⑤⑥⑦ 不产生任何
 *       {@code code_gen_task} / {@code artifact_result} 记录；</li>
 *   <li>存在 1 条人工指定（MANUAL）关联后，同一确认动作放行并推进流程。</li>
 * </ol>
 */
@SpringBootTest
@Transactional
class FeatureStoryRepoGateTest {

    @Autowired
    private StageConfirmService stageConfirmService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private ArtifactResultRepository artifactResultRepository;
    @Autowired
    private RepoScopeResolver repoScopeResolver;
    @Autowired
    private IdGenerator idGenerator;

    /** 新建一条处于 ④ 待确认、且没有任何 ReqRepoLink 的需求。 */
    private Requirement freshFeatureStoryRequirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-GATE-" + r.getId());
        r.setTitle("门禁用例需求（无涉及仓库）");
        r.setStatus(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM);
        r.setP0Unclosed(0);
        r.setP1Unclosed(0);
        r.setArchived(false);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    private User user(String username) {
        return userRepository.findByUsername(username).orElseThrow();
    }

    @Test
    void confirmBlockedWhenNoRepoLinkAndStatusNotAdvanced() {
        Requirement req = freshFeatureStoryRequirement();
        assertEquals(0L, reqRepoLinkRepository.countByRequirementId(req.getId()));

        BusinessException e = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(req.getId(), "FEATURE_STORY", user("reqm"), "确认特性与故事"));

        // ① 409 + 可指导动作的文案
        assertEquals(409, e.getCode(), "仓库未确认必须是 409，实际消息：" + e.getMessage());
        assertTrue(e.getMessage().contains("仓库与交付设定"), "文案必须指引用户动作：" + e.getMessage());
        assertTrue(e.getMessage().contains("0 个仓库"), "文案必须说明当前关联数：" + e.getMessage());

        // ② 状态不前进（仍可重试）
        Requirement after = requirementRepository.findById(req.getId()).orElseThrow();
        assertEquals(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM, after.getStatus(),
                "阻断时需求状态不得被推进");

        // ③ ⑤⑥⑦ 无任何产物
        assertEquals(0, codeGenTaskRepository.findByRequirementId(req.getId()).size(),
                "阻断时不得产生 code_gen_task");
        assertTrue(artifactResultRepository.findByRequirementIdAndStage(
                        req.getId(), com.bank.aird.enums.MergedStageEnum.CODE_GEN_REVIEW).isEmpty(),
                "阻断时不得产生 ⑤ 代码生成产物");
        assertTrue(artifactResultRepository.findByRequirementIdAndStage(
                        req.getId(), com.bank.aird.enums.MergedStageEnum.UNIT_TEST_VERIFY).isEmpty(),
                "阻断时不得产生 ⑥ 单元测试产物");
        assertTrue(artifactResultRepository.findByRequirementIdAndStage(
                        req.getId(), com.bank.aird.enums.MergedStageEnum.API_CASE_TEST).isEmpty(),
                "阻断时不得产生 ⑦ 接口测试产物");
    }

    @Test
    void confirmBlockedWhenOnlyAiLinksNotConfirmed() {
        Requirement req = freshFeatureStoryRequirement();
        // 只有 AI 推测、未经人工确认 → 不放行（避免「AI 猜了几个仓库」冒充人工确认）
        ReqRepoLink aiLink = new ReqRepoLink();
        aiLink.setId(idGenerator.nextId());
        aiLink.setRequirementId(req.getId());
        aiLink.setRepoId(repoRepository.findAll().get(0).getId());
        aiLink.setSource(LinkSource.AI);
        aiLink.setReason("AI 推测：命中关键词");
        aiLink.setHumanOverridden(false);
        aiLink.setCreatedAt(Instant.now());
        aiLink.setUpdatedAt(Instant.now());
        reqRepoLinkRepository.save(aiLink);

        BusinessException e = assertThrows(BusinessException.class, () ->
                stageConfirmService.confirm(req.getId(), "FEATURE_STORY", user("reqm"), "确认特性与故事"));
        assertEquals(409, e.getCode(), "仅 AI 关联未人工确认必须阻断：" + e.getMessage());
        assertTrue(e.getMessage().contains("判断口径"), "非零关联时文案需说明判断口径：" + e.getMessage());
        assertEquals(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM,
                requirementRepository.findById(req.getId()).orElseThrow().getStatus());
    }

    @Test
    void confirmPassesAfterManualRepoLink() {
        Requirement req = freshFeatureStoryRequirement();
        ReqRepoLink manual = new ReqRepoLink();
        manual.setId(idGenerator.nextId());
        manual.setRequirementId(req.getId());
        manual.setRepoId(repoRepository.findAll().get(0).getId());
        manual.setSource(LinkSource.MANUAL);
        manual.setReason("演示数据");
        manual.setHumanOverridden(true);
        manual.setCreatedAt(Instant.now());
        manual.setUpdatedAt(Instant.now());
        reqRepoLinkRepository.save(manual);

        assertTrue(repoScopeResolver.inspectRepoScope(req.getId()).confirmed(), "人工指定后门禁应放行");

        Requirement saved = stageConfirmService.confirm(req.getId(), "FEATURE_STORY", user("reqm"), "确认特性与故事");
        // ④ 确认后自动链推进（该用例需求无故事，⑤⑥⑦ 直接通过）→ 最终进入 ⑧ 测试报告待确认
        assertEquals(RequirementStatus.REPORT_PENDING_CONFIRM, saved.getStatus(),
                "门禁放行后应沿自动链推进到 ⑧ 待确认");
    }
}
