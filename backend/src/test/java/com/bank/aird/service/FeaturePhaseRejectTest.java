package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.Feature;
import com.bank.aird.entity.FeaturePhaseRecord;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.SubmitTestStatus;
import com.bank.aird.enums.UatStatus;
import com.bank.aird.repository.FeaturePhaseRecordRepository;
import com.bank.aird.repository.FeatureRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ⑫ 提测退回 / ⑬ UAT 退回（P1-3）。
 *
 * <p>关键语义：默认 {@code STORY_REWORK} —— 只把特性阶段置退回态，<b>需求状态原地不动</b>，
 * 于是 ⑧ 卡点不会被二次确认破坏；{@code BACK_TO_SPEC_GEN} 才是「拉回 ⑤ 重跑」的强动作，
 * 且必须过投产守卫。</p>
 */
@SpringBootTest
@Transactional
class FeaturePhaseRejectTest {

    @Autowired
    private SubmitTestService submitTestService;
    @Autowired
    private FeatureRepository featureRepository;
    @Autowired
    private FeaturePhaseRecordRepository phaseRecordRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserRepository userRepository;

    private User user(String username) {
        return userRepository.findByUsername(username).orElseThrow();
    }

    private BusinessException assertThrowsWithCode(int code, org.junit.jupiter.api.function.Executable ex) {
        BusinessException e = assertThrows(BusinessException.class, ex);
        assertEquals(code, e.getCode(), "错误码应为 " + code + "，实际消息：" + e.getMessage());
        return e;
    }

    /** 已完成需求下、尚未提测的特性（与既有 SubmitTestServiceTest 同一取材口径）。 */
    private Feature eligibleFeature() {
        return featureRepository.findAll().stream()
                .filter(f -> {
                    Requirement r = requirementRepository.findById(f.getRequirementId()).orElse(null);
                    if (r == null || r.getStatus() != RequirementStatus.COMPLETED) {
                        return false;
                    }
                    return phaseRecordRepository.findByFeatureId(f.getId())
                            .map(rec -> rec.getSubmitTestStatus() == SubmitTestStatus.NOT_SUBMITTED)
                            .orElse(true);
                })
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("演示数据缺少可提测特性"));
    }

    @Test
    void rejectSubmitTestRequiresReasonAndSubmittedStatus() {
        Feature feature = eligibleFeature();
        // 未提测 → 409（只有「已提测」可退回）
        assertThrowsWithCode(409, () ->
                submitTestService.rejectSubmitTest(feature.getId(), user("reqm"), "不该能退回",
                        "STORY_REWORK", null));

        submitTestService.submitTest(feature.getId(), user("reqm"), null);
        // 原因必填 → 400
        assertThrowsWithCode(400, () ->
                submitTestService.rejectSubmitTest(feature.getId(), user("reqm"), "  ", "STORY_REWORK", null));
        // 越权角色 → 403（需需求管理员/QA）
        assertThrowsWithCode(403, () ->
                submitTestService.rejectSubmitTest(feature.getId(), user("dev"), "开发无权退回",
                        "STORY_REWORK", null));
    }

    @Test
    void submitTestRejectKeepsRequirementStatusAndRecordsRound() {
        Feature feature = eligibleFeature();
        Long requirementId = feature.getRequirementId();
        RequirementStatus statusBefore = requirementRepository.findById(requirementId).orElseThrow().getStatus();
        Long storyId = userStoryRepository.findByFeatureId(feature.getId()).get(0).getId();

        submitTestService.submitTest(feature.getId(), user("reqm"), null);
        Map<String, Object> vo = submitTestService.rejectSubmitTest(feature.getId(), user("qa"),
                "故事异常分支未覆盖，退回开发返工", "STORY_REWORK", List.of(storyId));

        // 默认去向只动特性阶段，不动需求状态
        assertEquals(SubmitTestStatus.SUBMIT_TEST_REJECTED, vo.get("submitTestStatus"));
        assertEquals(statusBefore, vo.get("requirementStatus"), "STORY_REWORK 不得改变需求状态");
        assertNull(vo.get("generationTaskId"), "STORY_REWORK 不触发 AI 重跑");
        assertEquals(1, vo.get("rejectRound"));
        assertEquals(List.of(storyId), vo.get("storyIds"));
        assertTrue(((List<?>) vo.get("todosCreatedForRoles")).contains("DEVELOPER"),
                "返工待办应落给开发：" + vo.get("todosCreatedForRoles"));

        FeaturePhaseRecord rec = phaseRecordRepository.findByFeatureId(feature.getId()).orElseThrow();
        assertEquals(SubmitTestStatus.SUBMIT_TEST_REJECTED, rec.getSubmitTestStatus());
        assertEquals(1, rec.getSubmitTestRejectRound());
        assertNotNull(rec.getSubmitTestRejectTime());
        assertNotNull(rec.getSubmitTestRejectOperatorName());
        assertEquals("故事异常分支未覆盖，退回开发返工", rec.getSubmitTestRejectReason());
        assertTrue(rec.getSubmitTestRejectStoryIds().contains(String.valueOf(storyId)));

        // 退回后可重提（不需要额外状态复位）
        submitTestService.submitTest(feature.getId(), user("qa"), "整改后重新提测");
        assertEquals(SubmitTestStatus.SUBMITTED,
                phaseRecordRepository.findByFeatureId(feature.getId()).orElseThrow().getSubmitTestStatus());
    }

    @Test
    void uatRejectRequiresSubmittedAndSetsUatRejected() {
        Feature feature = eligibleFeature();
        // 未提测 → 409
        assertThrowsWithCode(409, () ->
                submitTestService.rejectUat(feature.getId(), user("qa"), "还没提测", "STORY_REWORK", null));

        submitTestService.submitTest(feature.getId(), user("reqm"), null);
        Map<String, Object> vo = submitTestService.rejectUat(feature.getId(), user("reqm"),
                "UAT 结论：审批超时兜底未验证", "STORY_REWORK", null);

        assertEquals(UatStatus.UAT_REJECTED, vo.get("uatStatus"));
        assertEquals(SubmitTestStatus.SUBMITTED, vo.get("submitTestStatus"),
                "STORY_REWORK 不应重置提测状态");
        FeaturePhaseRecord rec = phaseRecordRepository.findByFeatureId(feature.getId()).orElseThrow();
        assertEquals(UatStatus.UAT_REJECTED, rec.getUatStatus());
        assertEquals(1, rec.getUatRejectRound());
        assertNotNull(rec.getUatRejectReason());
    }

    @Test
    void backToSpecGenPullsRequirementBackAndCreatesGenerationTask() {
        Feature feature = eligibleFeature();
        Long requirementId = feature.getRequirementId();
        assertEquals(RequirementStatus.COMPLETED, requirementRepository.findById(requirementId).orElseThrow().getStatus());

        submitTestService.submitTest(feature.getId(), user("reqm"), null);
        Map<String, Object> vo = submitTestService.rejectSubmitTest(feature.getId(), user("qa"),
                "提测结论与 AC 不符，需回到代码生成重跑", "BACK_TO_SPEC_GEN", null);

        assertEquals(SubmitTestStatus.NOT_SUBMITTED, vo.get("submitTestStatus"), "回退开发需重置提测状态");
        assertNotEquals(RequirementStatus.COMPLETED, vo.get("requirementStatus"), "应离开已完成终态");
        assertNotNull(vo.get("generationTaskId"), "回退开发必须落生成任务");
        // SYNC 下重跑在调用方事务内完成，最终应回到 ⑧ 待确认
        assertEquals(RequirementStatus.REPORT_PENDING_CONFIRM, vo.get("requirementStatus"));
        assertFalse(requirementRepository.findById(requirementId).orElseThrow().getStatus().isTerminal());
    }
}
