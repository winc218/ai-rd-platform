package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageBlockRecord;
import com.bank.aird.entity.User;
import com.bank.aird.enums.BlockActionEnum;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.ArtifactResultRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageBlockRecordRepository;
import com.bank.aird.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0#3 阻断放行补 ④ 门禁（{@code BlockHandlerService.handle} 的 FORCE_PASS 分支）。
 *
 * <p>覆盖方案的五个用例：</p>
 * <ol>
 *   <li>无仓库关联时放行 → 409，状态不前进、阻断记录仍为待处置、⑤⑥⑦ 无产物；</li>
 *   <li>仅 AI 关联（未人工确认）仍 → 409，文案给出判断口径；</li>
 *   <li>人工确认（MANUAL）后放行成功，记录 {@code action=FORCE_PASS}、{@code forcedPass=true}；</li>
 *   <li>RETRY / TERMINATE 不触发门禁（守卫只挂在 FORCE_PASS）；</li>
 *   <li>门禁失败后 {@code currentBlock} 仍可查到，补齐仓库后可原地重试成功。</li>
 * </ol>
 *
 * <p>关键断言是「先校验、后写库」：被拒时需求仍是 {@code BLOCKED}、阻断记录 {@code action=null}、
 * 没有任何 ⑤⑥⑦ 产物，用户补齐仓库后可直接重试。</p>
 */
@SpringBootTest
@Transactional
class BlockHandlerRepoGateTest {

    @Autowired
    private BlockHandlerService blockHandlerService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private StageBlockRecordRepository blockRecordRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private ArtifactResultRepository artifactResultRepository;
    @Autowired
    private IdGenerator idGenerator;

    /** 新建一条 BLOCKED 需求 + 一条待处置的 ⑤ 阻断记录（无任何仓库关联）。 */
    private Requirement blockedRequirementWithRecord() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-BLOCK-" + r.getId());
        r.setTitle("阻断放行门禁用例需求（无涉及仓库）");
        r.setStatus(RequirementStatus.BLOCKED);
        r.setP0Unclosed(0);
        r.setP1Unclosed(0);
        r.setArchived(false);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        requirementRepository.save(r);

        StageBlockRecord record = new StageBlockRecord();
        record.setId(idGenerator.nextId());
        record.setRequirementId(r.getId());
        record.setStage(MergedStageEnum.CODE_GEN_REVIEW);
        record.setReason("⑤ 代码生成评审第 3 轮仍未通过（演示阻断）");
        record.setRetryRounds(3);
        record.setMaxRetryRounds(3);
        record.setCreatedAt(Instant.now());
        blockRecordRepository.save(record);
        return r;
    }

    private User reqManager() {
        return userRepository.findByUsername("reqm").orElseThrow();
    }

    private ReqRepoLink addLink(Long requirementId, LinkSource source) {
        ReqRepoLink link = new ReqRepoLink();
        link.setId(idGenerator.nextId());
        link.setRequirementId(requirementId);
        link.setRepoId(repoRepository.findAll().get(0).getId());
        link.setSource(source);
        link.setReason(source == LinkSource.MANUAL ? "人工指定" : "AI 推测：命中关键词");
        link.setHumanOverridden(source == LinkSource.MANUAL);
        link.setCreatedAt(Instant.now());
        link.setUpdatedAt(Instant.now());
        return reqRepoLinkRepository.save(link);
    }

    private long codeGenTaskCount(Long requirementId) {
        return codeGenTaskRepository.findByRequirementId(requirementId).size();
    }

    @Test
    void forcePassBlockedWhenNoRepoLinkAndNoSideEffects() {
        Requirement req = blockedRequirementWithRecord();
        User operator = reqManager();

        BusinessException e = assertThrows(BusinessException.class, () ->
                blockHandlerService.handle(req.getId(), "FORCE_PASS", operator, "演示阻断放行"));

        // ① 409 + 可指导动作的文案
        assertEquals(409, e.getCode(), "无仓库时放行必须 409，实际：" + e.getMessage());
        assertTrue(e.getMessage().contains("仓库与交付设定"), "文案必须指引用户动作：" + e.getMessage());
        assertTrue(e.getMessage().contains("0 个仓库"), "文案必须说明当前关联数：" + e.getMessage());

        // ② 状态不前进（仍可原地重试）
        requirementRepository.flush();
        assertEquals(RequirementStatus.BLOCKED,
                requirementRepository.findById(req.getId()).orElseThrow().getStatus(),
                "被门禁拒绝时需求状态不得被推进");

        // ③ 阻断记录仍为待处置态（action 未被提前写入）
        StageBlockRecord record = blockRecordRepository
                .findTopByRequirementIdAndActionIsNullOrderByCreatedAtDesc(req.getId()).orElse(null);
        assertNotNull(record, "被拒绝后阻断记录必须仍是待处置态，否则用户无法重试");
        assertNull(record.getAction());
        assertFalse(Boolean.TRUE.equals(record.getForcedPass()));

        // ④ ⑤⑥⑦ 无任何产物
        assertEquals(0, codeGenTaskCount(req.getId()), "阻断不得产生 code_gen_task");
        assertTrue(artifactResultRepository.findByRequirementIdAndStage(
                        req.getId(), MergedStageEnum.CODE_GEN_REVIEW).isEmpty(),
                "阻断不得产生 ⑤ 产物");
        assertTrue(artifactResultRepository.findByRequirementIdAndStage(
                        req.getId(), MergedStageEnum.UNIT_TEST_VERIFY).isEmpty(),
                "阻断不得产生 ⑥ 产物");
        assertTrue(artifactResultRepository.findByRequirementIdAndStage(
                        req.getId(), MergedStageEnum.API_CASE_TEST).isEmpty(),
                "阻断不得产生 ⑦ 产物");
    }

    @Test
    void forcePassBlockedWhenOnlyAiLinks() {
        Requirement req = blockedRequirementWithRecord();
        addLink(req.getId(), LinkSource.AI);

        BusinessException e = assertThrows(BusinessException.class, () ->
                blockHandlerService.handle(req.getId(), "FORCE_PASS", reqManager(), "演示阻断放行"));

        assertEquals(409, e.getCode(), "仅 AI 关联（未人工确认）必须阻断：" + e.getMessage());
        assertTrue(e.getMessage().contains("判断口径"), "非零关联时文案需说明判断口径：" + e.getMessage());
        assertEquals(RequirementStatus.BLOCKED,
                requirementRepository.findById(req.getId()).orElseThrow().getStatus(),
                "仅 AI 关联不得放行");
    }

    @Test
    void forcePassSucceedsAfterManualRepoLink() {
        Requirement req = blockedRequirementWithRecord();
        addLink(req.getId(), LinkSource.MANUAL);

        Requirement saved = assertDoesNotThrow(() ->
                blockHandlerService.handle(req.getId(), "FORCE_PASS", reqManager(), "仓库已确认，强制放行"));

        // 放行后沿自动链推进（该用例无故事，⑤⑥⑦ 直接通过 → ⑧ 待确认）
        assertEquals(RequirementStatus.REPORT_PENDING_CONFIRM, saved.getStatus(),
                "人工确认仓库后放行应推进流程，实际：" + saved.getStatus());
        StageBlockRecord record = blockRecordRepository
                .findByRequirementIdOrderByCreatedAtDesc(req.getId()).get(0);
        assertEquals(BlockActionEnum.FORCE_PASS, record.getAction());
        assertTrue(Boolean.TRUE.equals(record.getForcedPass()), "放行记录必须标记 forcedPass=true");
        assertEquals("仓库已确认，强制放行", record.getForcedPassReason());
    }

    @Test
    void retryAndTerminateDoNotTriggerRepoGate() {
        // RETRY：原地重跑，不跨 ④→⑤ 边界，无仓库也不得被 ④ 门禁拦下
        Requirement retryReq = blockedRequirementWithRecord();
        Requirement afterRetry = assertDoesNotThrow(() ->
                blockHandlerService.handle(retryReq.getId(), "RETRY", reqManager(), "重试一轮"));
        assertEquals(RequirementStatus.REPORT_PENDING_CONFIRM, afterRetry.getStatus(),
                "RETRY 不应被 ④ 门禁拦截（守卫只挂在 FORCE_PASS）");

        // TERMINATE：终态，不进入 ⑤，同样不得被 ④ 门禁拦下
        Requirement terminateReq = blockedRequirementWithRecord();
        Requirement afterTerminate = assertDoesNotThrow(() ->
                blockHandlerService.handle(terminateReq.getId(), "TERMINATE", reqManager(), "需求取消"));
        assertEquals(RequirementStatus.TERMINATED, afterTerminate.getStatus(),
                "无仓库时 TERMINATE 仍应成功（终态不跨 ④→⑤ 边界）");
    }

    @Test
    void gateFailureKeepsBlockPendingAndRetryable() {
        Requirement req = blockedRequirementWithRecord();

        // 第一次放行：被门禁拒绝，阻断记录仍是待处置态
        BusinessException e = assertThrows(BusinessException.class, () ->
                blockHandlerService.handle(req.getId(), "FORCE_PASS", reqManager(), "第一次放行"));
        assertEquals(409, e.getCode());
        StageBlockRecord pending = blockRecordRepository
                .findTopByRequirementIdAndActionIsNullOrderByCreatedAtDesc(req.getId()).orElse(null);
        assertNotNull(pending, "被拒绝后 currentBlock 必须仍能查到，用户才能补齐仓库后重试");

        // 补齐人工关联后原地重试：成功推进
        addLink(req.getId(), LinkSource.MANUAL);
        Requirement saved = blockHandlerService.handle(req.getId(), "FORCE_PASS", reqManager(), "补齐仓库后放行");
        assertNotNull(saved.getId());
        assertEquals(BlockActionEnum.FORCE_PASS,
                blockRecordRepository.findByRequirementIdOrderByCreatedAtDesc(req.getId()).get(0).getAction(),
                "同一阻断记录应被本次放行处置");
        assertTrue(blockRecordRepository
                        .findTopByRequirementIdAndActionIsNullOrderByCreatedAtDesc(req.getId()).isEmpty(),
                "放行成功后 currentBlock 应为空");
    }
}
