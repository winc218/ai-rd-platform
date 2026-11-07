package com.bank.aird.service;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.repository.AuditLogRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 审计日志服务（全量留存、只读、支持导出）。
 */
@Service
public class AuditLogService {

    private final AuditLogRepository auditLogRepository;
    private final IdGenerator idGenerator;

    public AuditLogService(AuditLogRepository auditLogRepository, IdGenerator idGenerator) {
        this.auditLogRepository = auditLogRepository;
        this.idGenerator = idGenerator;
    }

    public void log(Long requirementId, Long actorId, String actorName, String action,
                    String stageFrom, String stageTo, Object detail) {
        AuditLog log = new AuditLog();
        log.setId(idGenerator.nextId());
        log.setRequirementId(requirementId);
        log.setActorId(actorId);
        log.setActorName(actorName);
        log.setAction(action);
        log.setStageFrom(stageFrom);
        log.setStageTo(stageTo);
        log.setDetailJson(detail == null ? null : JsonUtil.toJson(detail));
        log.setCreatedAt(Instant.now());
        auditLogRepository.save(log);
    }

    /**
     * 独立事务写审计（{@code REQUIRES_NEW}）——用于<b>阻断类留痕</b>：当外层业务事务因 fail-closed
     * 抛异常而回滚时，本方法在<b>独立事务</b>中提交，确保「身份未绑定 → 阻断」等合规留痕<b>不随回滚丢失</b>。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logRequiresNew(Long requirementId, Long actorId, String actorName, String action,
                               String stageFrom, String stageTo, Object detail) {
        log(requirementId, actorId, actorName, action, stageFrom, stageTo, detail);
    }

    public List<AuditLog> listByRequirement(Long requirementId) {
        return auditLogRepository.findByRequirementIdOrderByCreatedAtDesc(requirementId);
    }

    /** 该需求是否留有指定动作的审计（门禁判定用，避免全量扫描审计行）。 */
    public boolean existsAction(Long requirementId, String action) {
        return auditLogRepository.existsByRequirementIdAndAction(requirementId, action);
    }

    public List<AuditLog> listAll() {
        return auditLogRepository.findAllByOrderByCreatedAtDesc();
    }

    /** 导出（JSON 文本，供 CSV/JSON 下载）。 */
    public String exportJson() {
        List<Map<String, Object>> rows = listAll().stream().map(l -> {
            Map<String, Object> m = new java.util.LinkedHashMap<String, Object>();
            m.put("id", l.getId());
            m.put("requirementId", l.getRequirementId());
            m.put("actorName", l.getActorName());
            m.put("action", l.getAction());
            m.put("stageFrom", l.getStageFrom());
            m.put("stageTo", l.getStageTo());
            m.put("detail", l.getDetailJson());
            m.put("createdAt", l.getCreatedAt().toString());
            return m;
        }).toList();
        return JsonUtil.toJson(rows);
    }
}
