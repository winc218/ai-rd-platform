package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.Constants;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.dto.audit.AuditLogVO;
import com.bank.aird.dto.repo.PageVO;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.AuditLogRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 审计日志服务（全量留存、只读；列表数据库分页、导出封顶）。
 *
 * <p><b>处方 1（L 档 OOM 根因）</b>：原 {@code listAll()} 把 30 万行一次性装载（81.5 MB）并全量序列化。
 * 现在列表固定走 {@code PageVO}（1 条 count + 1 条分页查询，单页 ≤ 100 行），导出上限
 * {@link Constants#AUDIT_EXPORT_MAX_ROWS} 条、超限 400 要求按需求筛选——两条路径都有硬上限。</p>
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

    /** 该需求是否留有指定动作的审计（门禁判定用，避免全量扫描审计行）。 */
    public boolean existsAction(Long requirementId, String action) {
        return auditLogRepository.existsByRequirementIdAndAction(requirementId, action);
    }

    /**
     * 审计日志分页（契约见方案 §5.1）。
     *
     * <p>{@code page} 1 起、小于 1 归一为 1；{@code size} 钳制到 1..100（越界不报错）；
     * {@code requirementId} 为空 = 全局；需求不存在/非法 ID 返回空页，不 404。</p>
     *
     * @return 单页记录 + 总数 + 归一后的 page/size（排序固定 createdAt DESC, id DESC）
     */
    public PageVO<AuditLogVO> page(int page, int size, Long requirementId) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Constants.AUDIT_PAGE_MAX_SIZE, Math.max(1, size));
        Pageable pageable = PageRequest.of(safePage - 1, safeSize);
        Page<AuditLog> result = requirementId == null
                ? auditLogRepository.findAllByOrderByCreatedAtDescIdDesc(pageable)
                : auditLogRepository.findByRequirementIdOrderByCreatedAtDescIdDesc(requirementId, pageable);
        return PageVO.of(result.getContent().stream().map(this::toVO).toList(),
                result.getTotalElements(), safePage, safeSize);
    }

    /**
     * 导出（JSON 文本，供 CSV/JSON 下载）。
     *
     * <p>先取 {@code maxRows + 1} 行探测是否超限：命中上限即 400，提示按需求筛选后分批导出。
     * 不提供「全量导出」入口——那正是 L 档 OOM 的根因。</p>
     *
     * @param requirementId 为空 = 全局导出（仍受上限约束）
     * @param maxRows       上限（本轮 5 万条，见 {@link Constants#AUDIT_EXPORT_MAX_ROWS}）
     */
    public String exportJson(Long requirementId, int maxRows) {
        int limit = maxRows + 1;
        Pageable pageable = PageRequest.of(0, limit);
        List<AuditLog> rows = requirementId == null
                ? auditLogRepository.findAllByOrderByCreatedAtDescIdDesc(pageable).getContent()
                : auditLogRepository.findByRequirementIdOrderByCreatedAtDescIdDesc(requirementId, pageable)
                .getContent();
        if (rows.size() > maxRows) {
            throw new BusinessException(400, "导出上限 " + (maxRows / 10000) + " 万条，请按需求筛选后导出");
        }
        return JsonUtil.toJson(rows.stream().map(this::toExportRow).toList());
    }

    private AuditLogVO toVO(AuditLog log) {
        return new AuditLogVO(log.getId(), log.getRequirementId(), log.getActorId(), log.getActorName(),
                log.getAction(), log.getStageFrom(), log.getStageTo(),
                resolveStageLabel(log.getAction(), log.getStageFrom()),
                resolveStageLabel(log.getAction(), log.getStageTo()),
                log.getDetailJson(), log.getCreatedAt());
    }

    /** 阶段标签解析：CODEGEN 动作优先 CodeGenStatus，否则 RequirementStatus → CodeGenStatus 回落。 */
    private String resolveStageLabel(String action, String stage) {
        if (stage == null || stage.isBlank()) {
            return null;
        }
        if (action != null && action.startsWith("CODEGEN")) {
            String codegenLabel = codeGenLabel(stage);
            if (codegenLabel != null) {
                return codegenLabel;
            }
        }
        String requirementLabel = requirementLabel(stage);
        return requirementLabel != null ? requirementLabel : codeGenLabel(stage);
    }

    private String requirementLabel(String stage) {
        try {
            return RequirementStatus.valueOf(stage).getLabel();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private String codeGenLabel(String stage) {
        try {
            return CodeGenStatus.valueOf(stage).getLabel();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** 导出字段与改造前逐字段一致（外部脚本兼容），不追加标签字段。 */
    private Map<String, Object> toExportRow(AuditLog l) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", l.getId());
        m.put("requirementId", l.getRequirementId());
        m.put("actorName", l.getActorName());
        m.put("action", l.getAction());
        m.put("stageFrom", l.getStageFrom());
        m.put("stageTo", l.getStageTo());
        m.put("detail", l.getDetailJson());
        m.put("createdAt", l.getCreatedAt().toString());
        return m;
    }
}
