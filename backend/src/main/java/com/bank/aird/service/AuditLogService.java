package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.Constants;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.dto.audit.AuditLogVO;
import com.bank.aird.dto.repo.PageVO;
import com.bank.aird.entity.AuditLog;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.RequirementRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.criteria.Predicate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 审计日志服务（全量留存、只读；列表数据库分页、导出封顶）。
 *
 * <p><b>处方 1（L 档 OOM 根因）</b>：原 {@code listAll()} 把 30 万行一次性装载（81.5 MB）并全量序列化。
 * 现在列表固定走 {@code PageVO}（1 条 count + 1 条分页查询，单页 ≤ 100 行），导出上限
 * {@link Constants#AUDIT_EXPORT_MAX_ROWS} 条、超限 400 要求按需求筛选——两条路径都有硬上限。</p>
 *
 * <p><b>v1.1 A3 审计检索</b>：新增可选的 {@code requirementKeyword/action/from/to}，与
 * {@code requirementId}、{@code page/size} 向后兼容；条件由 Specification 动态组合（全空 = 旧行为）。
 * 关键字先解析为需求 ID 集合再分页，避免在审计表上 join 需求表；页内再用一次 {@code findAllById}
 * 批量补齐需求编号/标题（不引入逐行查询）。</p>
 */
@Service
public class AuditLogService {

    private final AuditLogRepository auditLogRepository;
    private final RequirementRepository requirementRepository;
    private final IdGenerator idGenerator;

    public AuditLogService(AuditLogRepository auditLogRepository,
                           RequirementRepository requirementRepository,
                           IdGenerator idGenerator) {
        this.auditLogRepository = auditLogRepository;
        this.requirementRepository = requirementRepository;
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

    /** 该需求最近一条指定动作的审计（B1：取确认时间/操作人；无记录返回 null）。 */
    public AuditLog latestAction(Long requirementId, String action) {
        return auditLogRepository
                .findTopByRequirementIdAndActionOrderByCreatedAtDescIdDesc(requirementId, action)
                .orElse(null);
    }

    /**
     * 兼容重载：仅按需求筛选（旧签名，测试与既有调用方零改动）。
     */
    public PageVO<AuditLogVO> page(int page, int size, Long requirementId) {
        return page(page, size, requirementId, null, null, null, null);
    }

    /**
     * 审计日志分页（契约见方案 §5.1 / v1.1 §8.1）。
     *
     * <p>{@code page} 1 起、小于 1 归一为 1；{@code size} 钳制到 1..100（越界不报错）；
     * 全部条件可空，全空时行为与旧版一致。{@code requirementKeyword} 空串视为未传；
     * 纯数字关键字同时精确匹配需求 ID；{@code from > to} 返回 400。</p>
     *
     * @return 单页记录 + 总数 + 归一后的 page/size（排序固定 createdAt DESC, id DESC）
     */
    public PageVO<AuditLogVO> page(int page, int size, Long requirementId, String requirementKeyword,
                                   String action, Instant from, Instant to) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Constants.AUDIT_PAGE_MAX_SIZE, Math.max(1, size));
        if (from != null && to != null && from.isAfter(to)) {
            throw new BusinessException(400, "时间范围非法：from 不能晚于 to");
        }
        List<Long> keywordRequirementIds = resolveKeywordIds(requirementKeyword);
        if (keywordRequirementIds != null && keywordRequirementIds.isEmpty()) {
            // 关键字没有命中任何需求 → 必然是空页（不要退化成全表扫描）
            return PageVO.of(List.of(), 0, safePage, safeSize);
        }
        String actionFilter = action == null || action.isBlank() ? null : action.trim();
        Specification<AuditLog> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (requirementId != null) {
                predicates.add(cb.equal(root.get("requirementId"), requirementId));
            }
            if (keywordRequirementIds != null) {
                predicates.add(root.get("requirementId").in(keywordRequirementIds));
            }
            if (actionFilter != null) {
                predicates.add(cb.equal(root.get("action"), actionFilter));
            }
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), to));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Pageable pageable = PageRequest.of(safePage - 1, safeSize,
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        Page<AuditLog> result = auditLogRepository.findAll(spec, pageable);
        Map<Long, Requirement> requirementById = requirementInfo(result.getContent());
        return PageVO.of(result.getContent().stream().map(log -> toVO(log, requirementById)).toList(),
                result.getTotalElements(), safePage, safeSize);
    }

    /**
     * 导出（JSON 文本，供 CSV/JSON 下载）。
     *
     * <p>先取 {@code maxRows + 1} 行探测是否超限：命中上限即 400，提示按需求筛选后分批导出。
     * 不提供「全量导出」入口——那正是 L 档 OOM 的根因。字段与 v1.0 完全一致（不追加新列）。</p>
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

    /** 关键字 → 需求 ID 集合：编号/标题模糊 + 纯数字精确匹配 ID；未传返回 null（= 不加条件）。 */
    private List<Long> resolveKeywordIds(String requirementKeyword) {
        if (requirementKeyword == null || requirementKeyword.isBlank()) {
            return null;
        }
        String keyword = requirementKeyword.trim();
        List<Long> ids = new ArrayList<>(requirementRepository.findIdsByCodeOrTitle(keyword));
        if (keyword.matches("\\d{1,19}")) {
            try {
                long exactId = Long.parseLong(keyword);
                if (!ids.contains(exactId)) {
                    ids.add(exactId);
                }
            } catch (NumberFormatException ignored) {
                // 纯数字但超出 Long 范围 → 只按编号/标题模糊匹配
            }
        }
        return ids;
    }

    /** 页内需求信息批量补齐（一次 findAllById，避免逐行查询）。 */
    private Map<Long, Requirement> requirementInfo(List<AuditLog> rows) {
        List<Long> ids = rows.stream()
                .map(AuditLog::getRequirementId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return requirementRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(Requirement::getId, requirement -> requirement));
    }

    private AuditLogVO toVO(AuditLog log, Map<Long, Requirement> requirementById) {
        Requirement requirement = log.getRequirementId() == null
                ? null : requirementById.get(log.getRequirementId());
        return new AuditLogVO(log.getId(), log.getRequirementId(), log.getActorId(), log.getActorName(),
                log.getAction(), log.getStageFrom(), log.getStageTo(),
                resolveStageLabel(log.getAction(), log.getStageFrom()),
                resolveStageLabel(log.getAction(), log.getStageTo()),
                log.getDetailJson(), log.getCreatedAt(),
                requirement == null ? null : requirement.getCode(),
                requirement == null ? null : requirement.getTitle());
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
