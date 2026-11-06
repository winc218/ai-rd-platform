package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Feature;
import com.bank.aird.entity.FeaturePhaseRecord;
import com.bank.aird.enums.SourceEnum;
import com.bank.aird.repository.FeaturePhaseRecordRepository;
import com.bank.aird.repository.FeatureRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 特性服务：在线增删改 + 牵头人维护 + 创建时预置特性阶段记录。
 */
@Service
public class FeatureService {

    private final FeatureRepository featureRepository;
    private final FeaturePhaseRecordRepository phaseRecordRepository;
    private final CodeGenerator codeGenerator;
    private final UserService userService;
    private final IdGenerator idGenerator;

    public FeatureService(FeatureRepository featureRepository,
                          FeaturePhaseRecordRepository phaseRecordRepository,
                          CodeGenerator codeGenerator, UserService userService,
                          IdGenerator idGenerator) {
        this.featureRepository = featureRepository;
        this.phaseRecordRepository = phaseRecordRepository;
        this.codeGenerator = codeGenerator;
        this.userService = userService;
        this.idGenerator = idGenerator;
    }

    /** 创建特性（创建时预置 FeaturePhaseRecord NOT_SUBMITTED/NOT_DONE）。 */
    @Transactional
    public Feature create(Long requirementId, String requirementCode, String name,
                          String description, SourceEnum source) {
        Feature f = new Feature();
        f.setId(idGenerator.nextId());
        f.setCode(codeGenerator.nextFeatureCode(requirementCode));
        f.setRequirementId(requirementId);
        f.setName(name);
        f.setDescription(description);
        f.setSource(source);
        f.setCreatedAt(Instant.now());
        f.setUpdatedAt(Instant.now());
        featureRepository.save(f);
        ensurePhaseRecord(f);
        return f;
    }

    /** 预置特性阶段记录（提测管理 LEFT JOIN 简化为预置行）。 */
    @Transactional
    public FeaturePhaseRecord ensurePhaseRecord(Feature feature) {
        return phaseRecordRepository.findByFeatureId(feature.getId()).orElseGet(() -> {
            FeaturePhaseRecord rec = new FeaturePhaseRecord();
            rec.setId(idGenerator.nextId());
            rec.setFeatureId(feature.getId());
            rec.setRequirementId(feature.getRequirementId());
            rec.setCreatedAt(Instant.now());
            rec.setUpdatedAt(Instant.now());
            return phaseRecordRepository.save(rec);
        });
    }

    @Transactional
    public Feature update(Long id, String name, String description, Long leader) {
        Feature f = getOrThrow(id);
        if (name != null) f.setName(name);
        if (description != null) f.setDescription(description);
        if (leader != null) f.setLeader(leader);
        f.setSource(SourceEnum.MANUAL_EDITED);
        f.setUpdatedAt(Instant.now());
        return featureRepository.save(f);
    }

    @Transactional
    public void delete(Long id) {
        Feature f = getOrThrow(id);
        phaseRecordRepository.findByFeatureId(id).ifPresent(phaseRecordRepository::delete);
        featureRepository.delete(f);
    }

    public Feature getOrThrow(Long id) {
        return featureRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("特性不存在: " + id));
    }

    public List<Feature> listByRequirement(Long requirementId) {
        return featureRepository.findByRequirementId(requirementId);
    }

    public Map<String, Object> toVO(Feature f) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", f.getId());
        vo.put("code", f.getCode());
        vo.put("requirementId", f.getRequirementId());
        vo.put("name", f.getName());
        vo.put("description", f.getDescription());
        vo.put("leaderId", f.getLeader());
        vo.put("leaderName", userService.nameOf(f.getLeader()));
        vo.put("source", f.getSource());
        vo.put("updatedAt", f.getUpdatedAt());
        return vo;
    }
}
