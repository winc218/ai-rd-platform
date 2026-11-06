package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.GenerationTask;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.GenerationTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageApprovalRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 打回记录查询服务（P0-2 读侧）。
 *
 * <p>返回值是「打回 + 确认 + 回滚」<b>混排时间线</b>：单表（{@code stage_approval}）天然有序，
 * 前端一次查询即可渲染「谁在什么时候因为什么打回、第几次、AI 是否已响应、响应在第几版」。</p>
 */
@Service
public class StageApprovalQueryService {

    /** 默认返回条数上限。 */
    private static final int DEFAULT_LIMIT = 50;
    /** 允许的最大返回条数。 */
    private static final int MAX_LIMIT = 200;

    private final StageApprovalRepository stageApprovalRepository;
    private final GenerationTaskRepository generationTaskRepository;
    private final RequirementRepository requirementRepository;

    public StageApprovalQueryService(StageApprovalRepository stageApprovalRepository,
                                     GenerationTaskRepository generationTaskRepository,
                                     RequirementRepository requirementRepository) {
        this.stageApprovalRepository = stageApprovalRepository;
        this.generationTaskRepository = generationTaskRepository;
        this.requirementRepository = requirementRepository;
    }

    /**
     * 查询操作记录（{@code operate_time desc}）。
     *
     * @param requirementId 需求 ID
     * @param stage         阶段过滤（MergedStageEnum.name()，可空）
     * @param action        动作过滤（APPROVE/REJECT/SUBMIT/ROLLBACK，可空）
     * @param limit         条数（缺省 50，最大 200）
     */
    public List<Map<String, Object>> list(Long requirementId, String stage, String action, Integer limit) {
        if (requirementRepository.findById(requirementId).isEmpty()) {
            throw BusinessException.notFound("需求不存在: " + requirementId);
        }
        int effectiveLimit = limit == null || limit <= 0 ? DEFAULT_LIMIT : limit;
        if (effectiveLimit > MAX_LIMIT) {
            throw new BusinessException(400, "limit 不能超过 " + MAX_LIMIT);
        }
        StageAction actionFilter = parseAction(action);
        String stageFilter = normalizeStage(stage);

        List<StageApproval> all = actionFilter != null
                ? stageApprovalRepository.findByRequirementIdAndActionOrderByOperateTimeDesc(requirementId, actionFilter)
                : stageApprovalRepository.findByRequirementIdOrderByOperateTimeDesc(requirementId);
        List<Map<String, Object>> result = new ArrayList<>();
        for (StageApproval approval : all) {
            if (stageFilter != null && !stageFilter.equalsIgnoreCase(approval.getStage())) {
                continue;
            }
            if (result.size() >= effectiveLimit) {
                break;
            }
            result.add(enrich(approval));
        }
        return result;
    }

    /** 单条打回记录 → 前端 VO（含生成状态 / 产物版本 / 响应时间）。 */
    private Map<String, Object> enrich(StageApproval approval) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", approval.getId());
        vo.put("stage", approval.getStage());
        vo.put("stageLabel", stageLabel(approval.getStage()));
        vo.put("action", approval.getAction());
        vo.put("rejectTarget", approval.getRejectTarget());
        vo.put("targetStage", approval.getTargetStage());
        vo.put("rejectSeq", approval.getRejectSeq());
        vo.put("escalationLevel", approval.getEscalationLevel());
        vo.put("operatorId", approval.getOperatorId());
        vo.put("operatorName", approval.getOperatorName());
        vo.put("operatorRole", approval.getOperatorRole());
        vo.put("operateTime", approval.getOperateTime());
        vo.put("comment", approval.getComment());
        vo.put("generationTaskId", approval.getGenerationTaskId());
        vo.put("respondedAt", approval.getRespondedAt());

        GenerationTask task = approval.getGenerationTaskId() == null ? null
                : generationTaskRepository.findById(approval.getGenerationTaskId()).orElse(null);
        vo.put("generationState", task == null ? null : task.getState());
        vo.put("generationTrigger", task == null ? null : task.getTriggerType());
        vo.put("artifactVersion", task == null ? null : task.getVersionTo());
        vo.put("artifactVersionFrom", task == null ? null : task.getVersionFrom());
        vo.put("revisionNote", task == null ? null : task.getRevisionNote());
        vo.put("generationError", task == null ? null : task.getErrorMessage());
        return vo;
    }

    private StageAction parseAction(String action) {
        if (action == null || action.isBlank()) {
            return null;
        }
        try {
            return StageAction.valueOf(action.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(400, "非法动作: " + action
                    + "（合法值：APPROVE/REJECT/SUBMIT/ROLLBACK）");
        }
    }

    private String normalizeStage(String stage) {
        if (stage == null || stage.isBlank()) {
            return null;
        }
        String trimmed = stage.trim();
        for (MergedStageEnum candidate : MergedStageEnum.values()) {
            if (candidate.name().equalsIgnoreCase(trimmed)) {
                return candidate.name();
            }
        }
        try {
            // 兼容前端短名（REQ_REVIEW / SPEC_REVIEW / FEATURE_STORY / TEST_REPORT）
            return StageKeys.toEnum(trimmed).name();
        } catch (RuntimeException ex) {
            throw new BusinessException(400, "非法阶段: " + stage);
        }
    }

    private String stageLabel(String stageName) {
        if (stageName == null) {
            return "-";
        }
        for (MergedStageEnum candidate : MergedStageEnum.values()) {
            if (candidate.name().equals(stageName)) {
                return candidate.getLabel();
            }
        }
        return stageName;
    }
}
