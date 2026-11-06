package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.RequirementPlan;
import com.bank.aird.enums.PlanStatus;
import com.bank.aird.repository.RequirementPlanRepository;
import com.bank.aird.repository.RequirementRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 需求计划服务：CRUD + 增量填充 + 计划评分汇总。
 */
@Service
public class RequirementPlanService {

    private final RequirementPlanRepository planRepository;
    private final RequirementRepository requirementRepository;
    private final UserService userService;
    private final IdGenerator idGenerator;

    public RequirementPlanService(RequirementPlanRepository planRepository,
                                  RequirementRepository requirementRepository,
                                  UserService userService, IdGenerator idGenerator) {
        this.planRepository = planRepository;
        this.requirementRepository = requirementRepository;
        this.userService = userService;
        this.idGenerator = idGenerator;
    }

    public List<Map<String, Object>> list() {
        return planRepository.findAll().stream()
                .sorted((a, b) -> b.getCreatedAt().compareTo(a.getCreatedAt()))
                .map(this::toVO).toList();
    }

    public Map<String, Object> toVO(RequirementPlan p) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", p.getId());
        vo.put("planCode", p.getPlanCode());
        vo.put("name", p.getName());
        vo.put("year", p.getYear());
        vo.put("description", p.getDescription());
        vo.put("ownerId", p.getOwnerId());
        vo.put("ownerName", userService.nameOf(p.getOwnerId()));
        vo.put("status", p.getStatus());
        vo.put("statusLabel", p.getStatus().getLabel());
        vo.put("requirementCount", requirementRepository.countByPlanId(p.getId()));
        vo.put("createdAt", p.getCreatedAt());
        return vo;
    }

    /** 计划详情 + 评分汇总（本计划需求评分表）。 */
    public Map<String, Object> detail(Long id) {
        RequirementPlan plan = getOrThrow(id);
        Map<String, Object> vo = toVO(plan);
        List<Map<String, Object>> scoreRows = requirementRepository.findByPlanId(id).stream()
                .map(r -> {
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("id", r.getId());
                    row.put("code", r.getCode());
                    row.put("title", r.getTitle());
                    row.put("totalScore", r.getTotalScore());
                    row.put("p0Unclosed", r.getP0Unclosed());
                    row.put("p1Unclosed", r.getP1Unclosed());
                    row.put("decision", r.getDecision());
                    row.put("decisionLabel", r.getDecision() == null ? null : r.getDecision().getLabel());
                    row.put("statusLabel", r.getStatus().getLabel());
                    return row;
                }).toList();
        vo.put("requirements", scoreRows);
        return vo;
    }

    @Transactional
    public RequirementPlan create(String planCode, String name, Integer year,
                                  String description, Long ownerId) {
        if (planRepository.existsByPlanCode(planCode)) {
            throw BusinessException.conflict("需求计划编号已存在：" + planCode);
        }
        RequirementPlan p = new RequirementPlan();
        p.setId(idGenerator.nextId());
        p.setPlanCode(planCode);
        p.setName(name);
        p.setYear(year);
        p.setDescription(description);
        p.setOwnerId(ownerId);
        p.setStatus(PlanStatus.IN_PROGRESS);
        p.setCreatedAt(Instant.now());
        p.setUpdatedAt(Instant.now());
        return planRepository.save(p);
    }

    @Transactional
    public RequirementPlan update(Long id, String name, Integer year, String description,
                                  Long ownerId, String status) {
        RequirementPlan p = getOrThrow(id);
        if (name != null) p.setName(name);
        if (year != null) p.setYear(year);
        if (description != null) p.setDescription(description);
        if (ownerId != null) p.setOwnerId(ownerId);
        if (status != null) p.setStatus(PlanStatus.valueOf(status));
        p.setUpdatedAt(Instant.now());
        return planRepository.save(p);
    }

    public RequirementPlan getOrThrow(Long id) {
        return planRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("需求计划不存在: " + id));
    }
}
