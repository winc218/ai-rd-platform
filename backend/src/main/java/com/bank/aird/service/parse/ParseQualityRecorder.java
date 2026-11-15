package com.bank.aird.service.parse;

import com.bank.aird.ai.AiThreeState;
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
    /**
     * 执行状态：<b>不知道</b>——写的人没给「要不要人工确认」这个结论。
     *
     * <p><b>为什么必须有这一档</b>：{@code needsHumanConfirm} 是三态，{@code null} = 没人写。
     * 这一档原来是自动拆箱（null 直接 NPE），顺手改成 {@code Boolean.TRUE.equals} 又会静默落成
     * {@link #STATUS_SUCCESS}——把「没人判断过」写进「成功」里，而这一列正是列表给用户看的那一格。
     * NPE 至少留一条栈；SUCCESS 会被人当结论用，且事后再也分不出来。所以宁可多一档。</p>
     *
     * <p><b>为什么不是 {@code DEGRADED}</b>：降级说的是「解析质量差」，与「要不要人看」是两个
     * 独立事实。用 DEGRADED 顶替未知，等于把「没人判断」藏在「质量差」后面。</p>
     *
     * <p><b>为什么不是 {@code FAILED}</b>：FAILED 会被读侧（{@code AiRunQueryService}）当成
     * 「这条留痕不算数」直接跳过，于是这条记录整个消失——比答错更糟。</p>
     */
    public static final String STATUS_UNKNOWN = "UNKNOWN";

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
        // 第三个 writer 也要贴 state：V29 给这一列的口径是「可空、无默认值，此后任何 NULL 只可能是漏写」
        // （历史行已在 V29:56 显式回填 UNKNOWN）。能走到这里就说明解析链真的跑过并算出了级别
        // （parsed.level() 是 int，签名保证有值），所以是 APPLIED 而不是 UNKNOWN——
        // 补 UNKNOWN 等于把「写者忘了说」永久伪装成「当时没有结论」，事后再也分不出来。
        row.setParseLevelState(AiThreeState.parseStateOfSuccess(parsed.level()));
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
        // 三态必须显式判：Boolean 进 if 是合法自动拆箱，编译器不会拦，null 会抛 NPE。
        // 而「要不要人工确认」是这一列最要紧的那个判断，不能靠「今天恰好非空」活着。
        Boolean confirm = parsed.needsHumanConfirm();
        if (Boolean.TRUE.equals(confirm)) {
            return STATUS_HUMAN_CONFIRM;
        }
        if (confirm == null) {
            // 写的人没说 → 就是不知道。不许落到 SUCCESS（把「没人判断」写成「查过、很好」），
            // 也不许借 DEGRADED（降级与否是另一件事）或 FAILED（读侧会跳过整条留痕）遮过去。
            return STATUS_UNKNOWN;
        }
        return parsed.degraded() ? STATUS_DEGRADED : STATUS_SUCCESS;
    }

    /**
     * 按阶段统计解析质量（对齐 §26.5 可观测：L1~L5 分布、重试率、L1/L2 占比）。
     *
     * <p><b>重试率的分母是「知道有没有重试」的那些行，不是全部解析行。</b>
     * V29 把 {@code retried} 改成可空之后，{@code null} = 不知道；把它算进分母、
     * 分子却不加，重试率会被系统性拉低，而且拉低多少取决于有多少行漏写——界面上看不出来。
     * 所以同时给出 {@code retriedKnown} / {@code retriedTrue} / {@code retriedUnknown}：
     * 读的人先看 known，再看比率；{@code known=0} 时 {@code retryRatio} 只能是 0，不能是 NaN。</p>
     *
     * @param stage 阶段标识；为空则统计全部
     */
    public QualityStats stats(String stage) {
        List<SkillExecutionLog> rows = logRepository.findAll().stream()
                .filter(r -> r.getParseLevel() != null)
                .filter(r -> stage == null || stage.equals(r.getStage()))
                .toList();
        Map<Integer, Long> distribution = new TreeMap<>();
        long retriedTrue = 0;
        long retriedKnown = 0;
        long retriedUnknown = 0;
        long lowQuality = 0;
        for (SkillExecutionLog r : rows) {
            distribution.merge(r.getParseLevel(), 1L, Long::sum);
            Boolean retried = r.getRetried();
            if (retried == null) {
                retriedUnknown++;
            } else {
                retriedKnown++;
                if (retried) {
                    retriedTrue++;
                }
            }
            if (r.getParseLevel() >= ResilientJsonParser.LEVEL_BRACKETED) {
                lowQuality++;
            }
        }
        long total = rows.size();
        long l1l2 = distribution.getOrDefault(ResilientJsonParser.LEVEL_DIRECT, 0L)
                + distribution.getOrDefault(ResilientJsonParser.LEVEL_FENCED, 0L);
        double l1l2Ratio = total == 0 ? 0.0 : (double) l1l2 / total;
        // 分母只算 known：unknown 的行不知道有没有重试，算进去就是拿沉默当「没重试」。
        double retryRatio = retriedKnown == 0 ? 0.0 : (double) retriedTrue / retriedKnown;
        double degradedRatio = total == 0 ? 0.0 : (double) lowQuality / total;
        return new QualityStats(stage, total, distribution, l1l2Ratio,
                retriedKnown, retriedTrue, retriedUnknown, retryRatio, degradedRatio);
    }

    /** 解析质量统计结果。 */
    public record QualityStats(
            String stage,
            long total,
            Map<Integer, Long> levelDistribution,
            double l1l2Ratio,
            long retriedKnown,
            long retriedTrue,
            long retriedUnknown,
            double retryRatio,
            double degradedRatio) {
    }
}
