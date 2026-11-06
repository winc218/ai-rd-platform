package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.Feature;
import com.bank.aird.entity.FeaturePhaseRecord;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.SubmitTestStatus;
import com.bank.aird.enums.UatStatus;
import com.bank.aird.repository.FeaturePhaseRecordRepository;
import com.bank.aird.repository.FeatureRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 阶段门禁校验（投产加入 / 提测 / UAT 完成 前置校验同源）。
 */
@Service
public class PhaseGateService {

    private final UserStoryRepository userStoryRepository;
    private final RequirementRepository requirementRepository;
    private final FeatureRepository featureRepository;
    private final FeaturePhaseRecordRepository phaseRecordRepository;

    public PhaseGateService(UserStoryRepository userStoryRepository,
                            RequirementRepository requirementRepository,
                            FeatureRepository featureRepository,
                            FeaturePhaseRecordRepository phaseRecordRepository) {
        this.userStoryRepository = userStoryRepository;
        this.requirementRepository = requirementRepository;
        this.featureRepository = featureRepository;
        this.phaseRecordRepository = phaseRecordRepository;
    }

    /**
     * 8 阶段全部通过判定（同源口径）：故事所属需求 status=已完成 且非阻断。
     */
    public boolean isAll8StagesPassed(Long userStoryId) {
        UserStory story = userStoryRepository.findById(userStoryId)
                .orElseThrow(() -> BusinessException.notFound("用户故事不存在: " + userStoryId));
        Requirement requirement = requirementRepository.findById(story.getRequirementId())
                .orElseThrow(() -> BusinessException.notFound("需求不存在"));
        return requirement.getStatus() == RequirementStatus.COMPLETED;
    }

    /** 投产加入前提：用户故事 8 阶段全部通过。 */
    public void assertAllPassed(Long userStoryId) {
        if (!isAll8StagesPassed(userStoryId)) {
            UserStory story = userStoryRepository.findById(userStoryId).orElseThrow();
            throw new BusinessException(400, "用户故事「" + story.getCode() + "」未完成 8 阶段全流程，不可加入投产");
        }
    }

    /** 提测前置校验：该特性下所有用户故事均完成前 8 阶段，且未重复提测。 */
    public void assertFeatureReadyForSubmitTest(Long featureId) {
        Feature feature = featureRepository.findById(featureId)
                .orElseThrow(() -> BusinessException.notFound("特性不存在: " + featureId));
        List<UserStory> stories = userStoryRepository.findByFeatureId(featureId);
        if (stories.isEmpty()) {
            throw new BusinessException(400, "该特性下无用户故事，无法提测");
        }
        for (UserStory s : stories) {
            if (!isAll8StagesPassed(s.getId())) {
                Requirement requirement = requirementRepository.findById(s.getRequirementId()).orElseThrow();
                throw new BusinessException(400, "该特性下仍有用户故事未完成 8 阶段："
                        + s.getCode() + "（需求当前状态：" + requirement.getStatus().getLabel() + "）");
            }
        }
        FeaturePhaseRecord rec = phaseRecordRepository.findByFeatureId(featureId).orElse(null);
        if (rec != null && rec.getSubmitTestStatus() == SubmitTestStatus.SUBMITTED) {
            throw BusinessException.conflict("该特性已提测，不可重复提测");
        }
    }

    /** UAT 完成前置校验：该特性已提测且 UAT 未完成。 */
    public void assertFeatureReadyForUatComplete(Long featureId) {
        FeaturePhaseRecord rec = phaseRecordRepository.findByFeatureId(featureId).orElse(null);
        if (rec == null || rec.getSubmitTestStatus() != SubmitTestStatus.SUBMITTED) {
            throw new BusinessException(400, "该特性尚未提测，无法标记 UAT 完成");
        }
        if (rec.getUatStatus() == UatStatus.DONE) {
            throw BusinessException.conflict("该特性 UAT 已完成，不可重复操作");
        }
    }
}
