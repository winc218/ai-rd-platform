package com.bank.aird.service.parse;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.config.AiParseConfig;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.repository.SkillExecutionLogRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 解析质量记录器（对齐 07 §26.5：复用 {@code SkillExecutionLog} 扩展字段，不新增解析框架）。
 *
 * <p>每次解析记录<b>命中级别（L1~L5）</b>+ 是否重试 + 是否降级 + 解析耗时，写入
 * {@code SkillExecutionLog.parseLevel/retried/degraded/parseCostMs}（V13 迁移扩展）。
 * 并据此提供质量指标（L1/L2 占比 = AI 输出质量指标），供解析质量看板统计。</p>
 */
@Service
public class ParseQualityRecorder {

    /** 执行状态：未降级（L1/L2）。 */
    public static final String STATUS_SUCCESS = "SUCCESS";
    /** 执行状态：降级（L3+，需关注）。 */
    public static final String STATUS_DEGRADED = "DEGRADED";
    /** 执行状态：需人工确认（L4/L5）。 */
    public static final String STATUS_HUMAN_CONFIRM = "VALIDATION_FAILED";

    private final SkillExecutionLogRepository logRepository;
    private final AiParseConfig config;
    private final IdGenerator idGenerator;

    public ParseQualityRecorder(SkillExecutionLogRepository logRepository,
                                AiParseConfig config,
                                IdGenerator idGenerator) {
        this.logRepository = logRepository;
        this.config = config;
        this.idGenerator = idGenerator;
    }

    /**
     * 记录一次解析质量。
     *
     * @param requirementId 需求（可空：为空则不落库）
     * @param stage         阶段标识（如 {@code REQUIREMENT_REVIEW}）
     * @param modelName     模型名（可空）
     * @param parsed        解析结果（含命中级别/降级/需人工确认）
     * @param retried       是否发生修复重试
     * @param parseCostMs   解析耗时（毫秒）
     */
    public void record(Long requirementId, String stage, String modelName,
                       AiJsonParser.ParsedJson parsed, boolean retried, long parseCostMs) {
        if (!config.isRecordQuality() || requirementId == null || parsed == null) {
            return;
        }
        Instant now = Instant.now();
        SkillExecutionLog row = new SkillExecutionLog();
        row.setId(idGenerator.nextId());
        row.setRequirementId(requirementId);
        row.setStage(stage);
        row.setModelName(modelName);
        row.setParseLevel(parsed.level());
        row.setRetried(retried);
        row.setDegraded(parsed.degraded());
        row.setParseCostMs(parseCostMs);
        row.setLatencyMs((int) Math.min(Integer.MAX_VALUE, Math.max(0L, parseCostMs)));
        row.setExecStatus(statusOf(parsed));
        row.setRound(0);
        row.setStartedAt(now.minusMillis(Math.max(0L, parseCostMs)));
        row.setFinishedAt(now);
        row.setStructuredOutputJson(parsed.json());
        row.setExecResultJson(JsonUtil.toJson(resultJson(parsed, retried, parseCostMs)));
        logRepository.save(row);
    }

    /** 解析质量明细 JSON（存入 {@code execResultJson}）。 */
    private Map<String, Object> resultJson(AiJsonParser.ParsedJson parsed, boolean retried, long parseCostMs) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("parseLevel", parsed.level());
        m.put("retried", retried);
        m.put("degraded", parsed.degraded());
        m.put("needsHumanConfirm", parsed.needsHumanConfirm());
        m.put("parseCostMs", parseCostMs);
        m.put("quality", ResilientJsonParser.qualityWeight(parsed.level()));
        return m;
    }

    private String statusOf(AiJsonParser.ParsedJson parsed) {
        if (parsed.needsHumanConfirm()) {
            return STATUS_HUMAN_CONFIRM;
        }
        return parsed.degraded() ? STATUS_DEGRADED : STATUS_SUCCESS;
    }

    /**
     * 按阶段统计解析质量（对齐 §26.5 可观测：L1~L5 分布、重试率、L1/L2 占比）。
     *
     * @param stage 阶段标识；为空则统计全部
     */
    public QualityStats stats(String stage) {
        List<SkillExecutionLog> rows = logRepository.findAll().stream()
                .filter(r -> r.getParseLevel() != null)
                .filter(r -> stage == null || stage.equals(r.getStage()))
                .toList();
        Map<Integer, Long> distribution = new TreeMap<>();
        long retried = 0;
        long lowQuality = 0;
        for (SkillExecutionLog r : rows) {
            distribution.merge(r.getParseLevel(), 1L, Long::sum);
            if (Boolean.TRUE.equals(r.getRetried())) {
                retried++;
            }
            if (r.getParseLevel() >= ResilientJsonParser.LEVEL_BRACKETED) {
                lowQuality++;
            }
        }
        long total = rows.size();
        long l1l2 = distribution.getOrDefault(ResilientJsonParser.LEVEL_DIRECT, 0L)
                + distribution.getOrDefault(ResilientJsonParser.LEVEL_FENCED, 0L);
        double l1l2Ratio = total == 0 ? 0.0 : (double) l1l2 / total;
        double retryRatio = total == 0 ? 0.0 : (double) retried / total;
        double degradedRatio = total == 0 ? 0.0 : (double) lowQuality / total;
        return new QualityStats(stage, total, distribution, l1l2Ratio, retryRatio, degradedRatio);
    }

    /** 解析质量统计结果。 */
    public record QualityStats(
            String stage,
            long total,
            Map<Integer, Long> levelDistribution,
            double l1l2Ratio,
            double retryRatio,
            double degradedRatio) {
    }
}
