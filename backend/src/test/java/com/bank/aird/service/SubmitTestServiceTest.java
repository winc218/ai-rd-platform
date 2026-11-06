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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 提测管理前置校验：提测=特性下所有故事完成前 8 阶段否则拒绝；
 * UAT 完成=已提测否则拒绝；越权角色 403；重复操作 409。
 */
@SpringBootTest
@Transactional
class SubmitTestServiceTest {

    @Autowired
    private SubmitTestService submitTestService;
    @Autowired
    private FeatureRepository featureRepository;
    @Autowired
    private FeaturePhaseRecordRepository phaseRecordRepository;
    @Autowired
    private RequirementRepository requirementRepository;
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

    /** 已完成需求下、尚未提测的特性。 */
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

    /** 未完成 8 阶段需求下的特性。 */
    private Feature incompleteFeature() {
        return featureRepository.findAll().stream()
                .filter(f -> {
                    Requirement r = requirementRepository.findById(f.getRequirementId()).orElse(null);
                    return r != null && r.getStatus() != RequirementStatus.COMPLETED
                            && !r.getStatus().isTerminal();
                })
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("演示数据缺少未完成需求的特性"));
    }

    @Test
    void submitTestRejectedWhenStoriesNotAllPassed() {
        Feature feature = incompleteFeature();
        BusinessException e = assertThrowsWithCode(400, () ->
                submitTestService.submitTest(feature.getId(), user("reqm"), null));
        assertTrue(e.getMessage().contains("未完成 8 阶段"), "应提示故事未完成 8 阶段：" + e.getMessage());
    }

    @Test
    void uatCompleteRejectedWhenNotSubmitted() {
        Feature feature = eligibleFeature();
        BusinessException e = assertThrowsWithCode(400, () ->
                submitTestService.uatComplete(feature.getId(), user("qa"), null));
        assertTrue(e.getMessage().contains("尚未提测"), "应提示尚未提测：" + e.getMessage());
    }

    @Test
    void submitTestWithWrongRoleReturns403() {
        Feature feature = eligibleFeature();
        // 开发人员无权提测（需需求管理员/QA）
        assertThrowsWithCode(403, () ->
                submitTestService.submitTest(feature.getId(), user("dev"), null));
    }

    @Test
    void submitThenUatHappyPathAndNoDuplicate() {
        Feature feature = eligibleFeature();
        Map<String, Object> vo = submitTestService.submitTest(feature.getId(), user("reqm"), "提测备注");
        assertEquals(SubmitTestStatus.SUBMITTED, vo.get("submitTestStatus"));
        // 留痕：操作人与时间
        FeaturePhaseRecord rec = phaseRecordRepository.findByFeatureId(feature.getId()).orElseThrow();
        assertNotNull(rec.getSubmitTestTime());
        assertNotNull(rec.getSubmitTestOperatorName());
        // 重复提测 → 409
        assertThrowsWithCode(409, () ->
                submitTestService.submitTest(feature.getId(), user("qa"), null));
        // UAT 完成
        Map<String, Object> uatVo = submitTestService.uatComplete(feature.getId(), user("qa"), null);
        assertEquals(UatStatus.DONE, uatVo.get("uatStatus"));
        // 重复 UAT → 409
        assertThrowsWithCode(409, () ->
                submitTestService.uatComplete(feature.getId(), user("reqm"), null));
    }

    @Test
    void listReflectsDisabledReasons() {
        Feature incomplete = incompleteFeature();
        Map<String, Object> item = submitTestService.list(null, null, null, user("reqm").getId())
                .stream()
                .filter(m -> incomplete.getId().equals(m.get("featureId")))
                .findFirst().orElseThrow();
        assertEquals(Boolean.FALSE, item.get("storiesAll8Passed"));
        assertEquals(Boolean.FALSE, item.get("canSubmitTest"));
        assertNotNull(item.get("submitDisabledReason"), "前置不满足必须给置灰原因");
        assertEquals(Boolean.FALSE, item.get("canUatComplete"));
        assertEquals("该特性尚未提测", item.get("uatDisabledReason"));
    }
}
