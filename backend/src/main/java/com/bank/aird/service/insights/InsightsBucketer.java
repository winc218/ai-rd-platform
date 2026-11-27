package com.bank.aird.service.insights;

import com.bank.aird.repository.insights.ApprRow;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 看板分桶与比率的<b>纯函数</b>集合：无 Spring 依赖、无状态、可纯单测。
 *
 * <p><b>为什么把这些逻辑从 service 里抽出来</b>：它们是本页最容易错、也最容易"看起来对"的部分——
 * 分母为 0 时返回 0 还是 null、上期为 0 时怎么说话、同毫秒的两条记录取哪条。
 * 混在 {@code InsightsSummaryService} 里就只能靠 {@code @SpringBootTest} 起容器来验，
 * 而这类断言本质上不需要数据库。抽成静态函数后，一条单测 3 毫秒。</p>
 *
 * <p><b>三条硬口径（改动前先读）</b>：</p>
 * <ol>
 *   <li><b>分母为 0 一律返回 {@code null}，不返回 0</b>：0% 与"没有数据"是两件事，
 *       页面上"一次通过率 0%"会让需求管理员去追责，而真相是本期没有确认记录（AC3 硬要求）；</li>
 *   <li><b>上期为 0 且本期 &gt; 0 → 「较上期 新增」</b>，绝不出现 {@code +∞%} / {@code +300%}（AC12）；</li>
 *   <li><b>同 {@code operateTime} 必须用雪花 id 兜底</b>：{@code Instant.now()} 在 Windows 上
 *       粒度约 1ms，同一毫秒连写多条是完全正常的（{@code StageApprovalRepository.java:20-24} 的实测事故）。
 *       只按时间排序时"最早一条"由物理顺序决定，同一份数据两次刷新指标会跳。</li>
 * </ol>
 */
public final class InsightsBucketer {

    /** 环比文案里的减号用 U+2212（真减号），不用连字符：连字符在中文字体下会与破折号混淆。 */
    private static final String MINUS = "\u2212";

    private InsightsBucketer() {
    }

    // ==================== 一：比率与均值 ====================

    /**
     * 一次通过率。
     *
     * @param firstPass 分子：没有被历史打回过的确认数
     * @param pairs     分母：本期确认对数（{@code n=}）
     * @return 0..1 的比率；<b>分母为 0 时返回 {@code null}</b>（不是 0.0、不是 1.0）
     */
    public static Double firstPassRate(long firstPass, long pairs) {
        if (pairs <= 0L) {
            return null;
        }
        return firstPass / (double) pairs;
    }

    /**
     * 算术均值。
     *
     * @param xs 样本（null 元素会被忽略）
     * @return 均值；样本为空或无有效值时为 {@code null}
     */
    public static Double mean(Collection<Double> xs) {
        if (xs == null || xs.isEmpty()) {
            return null;
        }
        double sum = 0.0;
        long count = 0L;
        for (Double x : xs) {
            if (x != null && !x.isNaN() && !x.isInfinite()) {
                sum += x;
                count++;
            }
        }
        return count == 0L ? null : sum / count;
    }

    /**
     * 整数样本的均值（延迟、token 之类的毫秒/计数值）。
     *
     * @param xs 样本（null 元素会被忽略）
     * @return 均值；无有效样本时 {@code null}
     */
    public static Double meanOfInts(Collection<Integer> xs) {
        if (xs == null || xs.isEmpty()) {
            return null;
        }
        double sum = 0.0;
        long count = 0L;
        for (Integer x : xs) {
            if (x != null) {
                sum += x;
                count++;
            }
        }
        return count == 0L ? null : sum / count;
    }

    // ==================== 二：环比文案 ====================

    /**
     * 计数型指标的环比中文短句（**服务端算好，前端不拼**）。
     *
     * @param current  本期值（null = 空态）
     * @param previous 上期值（null = 无上期数据）
     * @return 「较上期 +3」/「较上期 −1」/「较上期 新增」/「较上期 0」；null 表示不显示环比（快照指标）
     */
    public static String deltaText(Long current, Long previous) {
        if (current == null || previous == null) {
            return null;
        }
        if (previous == 0L) {
            // AC12：上期为 0 时不许出现 +∞% / +300%，也不许给「—」装作没有变化
            return current > 0L ? "较上期 新增" : "较上期 0";
        }
        long diff = current - previous;
        if (diff == 0L) {
            return "较上期 0";
        }
        return "较上期 " + (diff > 0 ? "+" + diff : MINUS + Math.abs(diff));
    }

    /**
     * 数值型指标（平均天数、平均延迟）的环比中文短句，保留 1 位小数。
     *
     * @param current  本期值
     * @param previous 上期值
     * @param unit     单位，例如「天」；传空串则不带单位
     * @return 如「较上期 −1.3 天」；两侧任一为 null 时返回 null
     */
    public static String deltaNumberText(Double current, Double previous, String unit) {
        if (current == null || previous == null) {
            return null;
        }
        if (previous == 0.0) {
            return current > 0.0 ? "较上期 新增" : "较上期 0" + suffix(unit);
        }
        double diff = current - previous;
        if (Math.abs(diff) < 0.05) {
            return "较上期 0" + suffix(unit);
        }
        String sign = diff > 0 ? "+" : MINUS;
        return "较上期 " + sign + oneDecimal(Math.abs(diff)) + suffix(unit);
    }

    /** 单位后缀（空单位不加空格）。 */
    private static String suffix(String unit) {
        return unit == null || unit.isBlank() ? "" : " " + unit;
    }

    /**
     * 保留 1 位小数并去掉末尾的 {@code .0}（页面上「+3 天」比「+3.0 天」自然）。
     *
     * @param value 非负值
     * @return 格式化字符串
     */
    public static String oneDecimal(double value) {
        BigDecimal rounded = BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP);
        if (rounded.stripTrailingZeros().scale() <= 0) {
            return rounded.toBigInteger().toString();
        }
        return rounded.toPlainString();
    }

    // ==================== 三：同毫秒 id 兜底 ====================

    /**
     * 每个需求只保留<b>最早的一条</b>确认（同时刻取 id 最小者）。
     *
     * <p><b>为什么是 id 最小而不是最大</b>：M6 要的是"这个需求在这个阶段<b>第一次</b>确认的那一次"。
     * 同毫秒的两条确认里，id 小的那条是先写的（雪花 id 单调递增）。取错方向会把
     * "首次通过是否干净"判成"最后一次通过是否干净"，而两者在反复回滚的需求上结论完全相反。</p>
     *
     * @param rows 同一阶段、action=APPROVE、落在窗口内的留痕（可含多个需求）
     * @return requirementId → 最早那条（保持插入顺序，便于断言）
     */
    public static Map<Long, ApprRow> earliestByRequirement(List<ApprRow> rows) {
        Map<Long, ApprRow> out = new LinkedHashMap<>();
        if (rows == null) {
            return out;
        }
        for (ApprRow row : rows) {
            if (row == null || row.requirementId() == null || row.operateTime() == null) {
                continue;
            }
            out.merge(row.requirementId(), row, (a, b) -> earlier(a, b) <= 0 ? a : b);
        }
        return out;
    }

    /**
     * 比较两条留痕的时间先后，时间相同时用 id 兜底（id 小 = 先发生）。
     *
     * @param a 左
     * @param b 右
     * @return 负数表示 a 更早
     */
    private static int earlier(ApprRow a, ApprRow b) {
        int byTime = a.operateTime().compareTo(b.operateTime());
        if (byTime != 0) {
            return byTime;
        }
        long idA = a.id() == null ? Long.MAX_VALUE : a.id();
        long idB = b.id() == null ? Long.MAX_VALUE : b.id();
        return Long.compare(idA, idB);
    }

    // ==================== 四：阶段停留 Top-N ====================

    /**
     * 一段停留。
     *
     * @param stage 阶段名（8 阶段口径）
     * @param days  停留天数
     * @param open  是否<b>尚未结束</b>（按截至时刻截断计算）
     */
    public record DwellSegment(String stage, double days, boolean open) {
    }

    /**
     * 某阶段的停留统计。
     *
     * @param stage        阶段名
     * @param avgDays      平均停留天数（含未结束段）
     * @param sampleSize   参与计算的段数
     * @param openSegments 其中未结束的段数（页面上单独说明，不让读者以为全都已闭合）
     */
    public record DwellStat(String stage, double avgDays, long sampleSize, long openSegments) {
    }

    /**
     * 按阶段求平均停留并取 Top-N（降序）。
     *
     * <p><b>未结束的段必须计入</b>（设计 §9.2 R7）：只统计已闭合段会让"最堵的那个需求"恰好缺席——
     * 它在某阶段停了 100 天还没动，正因为没有闭合就没有停留段。删掉这段逻辑等于让本页
     * 唯一要回答的问题（"哪个阶段最堵"）失效，而且失效方式很隐蔽：Top3 照样有数据，只是错的。</p>
     *
     * @param segments 停留段（可空）
     * @param limit    取前几名
     * @return 按平均天数降序的统计；天数相同按阶段名升序（保证同一份数据两次请求顺序一致）
     */
    public static List<DwellStat> dwellTop(List<DwellSegment> segments, int limit) {
        if (segments == null || segments.isEmpty() || limit <= 0) {
            return List.of();
        }
        Map<String, double[]> acc = new LinkedHashMap<>(); // [sumDays, count, openCount]
        for (DwellSegment segment : segments) {
            if (segment == null || segment.stage() == null) {
                continue;
            }
            double[] slot = acc.computeIfAbsent(segment.stage(), k -> new double[3]);
            slot[0] += Math.max(0.0, segment.days());
            slot[1] += 1;
            if (segment.open()) {
                slot[2] += 1;
            }
        }
        List<DwellStat> stats = new ArrayList<>();
        for (Map.Entry<String, double[]> entry : acc.entrySet()) {
            double[] slot = entry.getValue();
            long count = (long) slot[1];
            stats.add(new DwellStat(entry.getKey(), slot[0] / count, count, (long) slot[2]));
        }
        stats.sort(Comparator.comparingDouble(DwellStat::avgDays).reversed()
                .thenComparing(DwellStat::stage));
        return stats.size() <= limit ? List.copyOf(stats) : List.copyOf(stats.subList(0, limit));
    }

    // ==================== 五：Top-N 与日桶 ====================

    /**
     * 取前 N 名（<b>按 ranking 从大到小</b>）。
     *
     * <p><b>为什么参数是"大小"而不是"排序方向"</b>：调用方写
     * {@code topN(items, Comparator.comparing(...), 5)} 时想的是"这个值越大越该排前面"。
     * 若本方法要求传一个降序比较器，人人都要记得多写一个 {@code .reversed()}，
     * 忘写的那次不会报错，只会把「已等待最久 Top5」变成「已等待最短 Top5」——
     * 页面上照样是一张正常的表。所以由本方法统一反转。</p>
     *
     * <p>排序是稳定的（{@code List.sort} 保证），相同 ranking 的元素保持入参顺序。</p>
     *
     * @param items   候选
     * @param ranking 定义"谁更大"的比较器（自然大小即可）
     * @param limit   N
     * @param <T>     元素类型
     * @return 从大到小的前 N 名
     */
    public static <T> List<T> topN(Collection<T> items, Comparator<T> ranking, int limit) {
        if (items == null || items.isEmpty() || limit <= 0) {
            return List.of();
        }
        List<T> sorted = new ArrayList<>(items);
        sorted.sort(ranking.reversed());
        return sorted.size() <= limit ? List.copyOf(sorted) : List.copyOf(sorted.subList(0, limit));
    }

    /**
     * 按<b>北京时间</b>自然日分桶计数。
     *
     * <p><b>本轮没有消费者</b>：趋势图已被裁决裁掉（设计 §5.4 / §9.4 #3），此函数保持可用但未接线。
     * 保留它的理由是它承载了"日界按北京时间"这条口径的唯一可执行示例——
     * 以后要加趋势图时，照它做就不会退回 {@code LocalDate.now()}。
     * 若下一轮确认不做趋势图，应连同本方法与 {@code bucketByDay} 的单测一起删掉，不要留成死代码。</p>
     *
     * @param instants 时刻集合（null 元素忽略）
     * @return 北京时间日期 → 条数（按日期升序）
     */
    public static Map<LocalDate, Long> bucketByDay(Collection<Instant> instants) {
        Map<LocalDate, Long> out = new TreeMap<>();
        if (instants == null) {
            return out;
        }
        for (Instant instant : instants) {
            if (instant == null) {
                continue;
            }
            LocalDate day = LocalDate.ofInstant(instant, InsightsWindow.INSIGHTS_ZONE);
            out.merge(day, 1L, Long::sum);
        }
        return out;
    }
}
