package com.bank.aird.dto.insights;

import java.util.List;

/**
 * 三区：AI 执行（<b>维度固定「11 Skill 阶段 · 调用级」</b>）。
 *
 * <p><b>{@code dimensionLabel} 必须在页面可见文本里</b>（PRD §4.4 硬约束 2）。
 * 二区按需求计、三区按调用计，两个分母不同名不可比。</p>
 *
 * <p><b>与 {@code GET /ai/executions/cost} 的关系</b>：DTO 字段名与口径与
 * {@code AiRunQueryService.costByStage} 对齐（{@code calls} / {@code promptTokens} /
 * {@code completionTokens} / {@code totalTokens}），但<b>查询形态完全不同</b>
 * ——那边是"按单个 requirementId 全量装载"，这边是"全局 + 时间窗 + 只投影标量"。
 * <b>禁止把两者合并</b>：合并后必有一侧被迫全量装载（设计 §1.4）。</p>
 *
 * @param dimensionLabel    维度标签，固定「11 Skill 阶段 · 调用级」
 * @param calls             M11 调用次数（按模式拆分）
 * @param statusBreakdown   M12 四档执行状态 + 未知
 * @param latency           M13 平均延迟（按模式分组，绝不混算）
 * @param realToken         M15/M16 真实模型 token（覆盖率必须同句给出）
 * @param modelDistribution M14 按模型分布
 * @param costUnavailable   M17 金额成本恒定不可用
 */
public record AiExecutionVO(
        String dimensionLabel,
        CallsVO calls,
        StatusBreakdownVO statusBreakdown,
        LatencyVO latency,
        RealTokenVO realToken,
        List<ModelDistRowVO> modelDistribution,
        UnavailableVO costUnavailable) {

    /** 三区维度标签常量。 */
    public static final String DIMENSION_LABEL = "11 Skill 阶段 · 调用级";

    /**
     * M11 调用次数。
     *
     * @param total         本期总调用数
     * @param byMode        按 {@code ai_mode} 拆分；{@code ai_mode} 为 null 的行归 UNKNOWN
     * @param previousTotal 上期总调用数
     * @param deltaText     环比短句
     * @param emptyText     空态文案
     * @param meta          口径元数据（{@code biasNote} 必须写"失败路径 ai_mode 硬编码 REAL"）
     */
    public record CallsVO(
            Long total,
            ModeCountVO byMode,
            Long previousTotal,
            String deltaText,
            String emptyText,
            MetricMetaVO meta) {
    }

    /**
     * 按模式拆分的调用数。
     *
     * @param REAL    真实模型调用数
     * @param MOCK    Mock 调用数
     * @param UNKNOWN {@code ai_mode} 为空的行数
     */
    public record ModeCountVO(long REAL, long MOCK, long UNKNOWN) {
    }

    /**
     * M12 执行状态四档 + 未知。
     *
     * <p><b>{@code failureRate} 的分母固定为全部调用数</b>：{@code DEGRADED} /
     * {@code VALIDATION_FAILED} / {@code UNKNOWN} 也是"非成功"，但都不是"失败"。
     * 若写成 {@code failed/(success+failed)}，等于把降级行偷偷从分母里删掉，
     * 失败率会系统性偏高（设计 §9.2 R10 有专门单测钉死 1/6 而不是 1/4）。</p>
     *
     * @param success          成功数
     * @param degraded         降级数
     * @param validationFailed 校验失败数（需人工确认）
     * @param failed           失败数
     * @param unknown          状态为空/未知的行数
     * @param failureRate      failed / 全部调用；total=0 → null
     * @param previousFailureRate 上期失败率
     * @param deltaText        环比短句
     * @param emptyText        空态文案
     * @param meta             口径元数据
     */
    public record StatusBreakdownVO(
            long success,
            long degraded,
            long validationFailed,
            long failed,
            long unknown,
            Double failureRate,
            Double previousFailureRate,
            String deltaText,
            String emptyText,
            MetricMetaVO meta) {
    }

    /**
     * M13 平均延迟（<b>按模式分组</b>）。
     *
     * <p>不分组的均值是废数：Mock 毫秒级、真实模型秒级，混在一起得到的数谁都不像。
     * 所以这里三个模式各一栏，没有"总体平均"这个字段——<b>不给它留位置</b>，
     * 免得以后有人图省事去读它。</p>
     *
     * @param REAL      真实模型延迟
     * @param MOCK      Mock 延迟
     * @param UNKNOWN   模式未知的延迟
     * @param emptyText 三组都无样本时的文案
     * @param meta      口径元数据
     */
    public record LatencyVO(
            ModeMetricVO REAL,
            ModeMetricVO MOCK,
            ModeMetricVO UNKNOWN,
            String emptyText,
            MetricMetaVO meta) {
    }

    /**
     * 单个模式的延迟与样本数。
     *
     * @param avgSeconds 平均秒数；无样本 → null
     * @param samples    样本数
     */
    public record ModeMetricVO(Double avgSeconds, long samples) {
    }

    /**
     * M15/M16 真实模型 token 用量。
     *
     * <p><b>硬约束（PRD §8 Q1）</b>：任何展示必须同句给出「X tokens（覆盖 N/M 次调用 · 仅真实模型）」，
     * 覆盖信息不得折叠进 tooltip；覆盖率 &lt; 95% 另加「实际用量更高」。
     * 所以 {@code coveredCalls} / {@code totalRealCalls} / {@code coverageRate} 是<b>必填字段</b>，
     * 不是可选装饰。</p>
     *
     * @param totalTokens      prompt+completion（仅 REAL 且 token 非 null 的行）；null = 空态
     * @param promptTokens     输入 token 合计
     * @param completionTokens 输出 token 合计
     * @param coveredCalls     有 token 的 REAL 行数（分子）
     * @param totalRealCalls   REAL 行总数（分母）
     * @param coverageRate     covered/total；total=0 → null
     * @param emptyState       coverageRate 为 null 或 0 → true（前端据此<b>只渲染空态文案</b>）
     * @param emptyText        空态文案（「本期无可用 token 数据…」）
     * @param meta             口径元数据（必须写三类缺口）
     */
    public record RealTokenVO(
            Long totalTokens,
            Long promptTokens,
            Long completionTokens,
            long coveredCalls,
            long totalRealCalls,
            Double coverageRate,
            boolean emptyState,
            String emptyText,
            MetricMetaVO meta) {
    }

    /**
     * M14 按模型分布的一行。
     *
     * @param modelName        模型名；null → 页面显示「未记录」
     * @param aiMode           REAL / MOCK / UNKNOWN
     * @param calls            该组调用数
     * @param failed           该组失败数
     * @param failureRate      failed/calls；calls=0 → null
     * @param avgLatencySeconds 该组平均延迟秒数；无样本 → null
     * @param totalTokens      仅 REAL 且非 null 时有值，其他组 null
     * @param tokensCoveredCalls 该组有 token 的调用数
     */
    public record ModelDistRowVO(
            String modelName,
            String aiMode,
            long calls,
            long failed,
            Double failureRate,
            Double avgLatencySeconds,
            Long totalTokens,
            long tokensCoveredCalls) {
    }

    /**
     * 恒定不可用的指标（M17 金额成本 / M20 到合并耗时）。
     *
     * <p>{@code available} 恒为 {@code false}：本版拿不到单价也拿不到 merge 时间，
     * 与其给一个"看起来有值"的估算，不如明确说没有（PRD §3.3）。</p>
     *
     * @param available 恒 false
     * @param reason    为什么拿不到（原样展示给用户）
     */
    public record UnavailableVO(boolean available, String reason) {
    }
}
