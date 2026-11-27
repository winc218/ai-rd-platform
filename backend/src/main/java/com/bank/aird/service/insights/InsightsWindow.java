package com.bank.aird.service.insights;

import com.bank.aird.common.BusinessException;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * 看板时间窗值对象：<b>全仓唯一的"日界"换算出口</b>。
 *
 * <p><b>为什么必须集中在一处</b>：本仓所有时间列都是 {@code Instant}（UTC 存储），
 * 而页面上的"近 7 天"是给人看的，必须按<b>北京时间</b>切日界。
 * 一旦某个指标用 UTC 日界、另一个用北京日界，同一页上两个数字会差 8 小时的数据，
 * 而这种错在页面上看起来完全正常（没有报错、数字也合理）。所以日界只在这里算，
 * 其他任何地方都不许自己 {@code LocalDate.now()}。</p>
 *
 * <p><b>{@code INSIGHTS_ZONE} 是常量，禁止 {@code ZoneId.systemDefault()}</b>（裁决 D3）。
 * 用系统默认时区意味着"同一个 jar 在运维的笔记本上和在服务器上给出的日报不同"，
 * 而这正是本仓已经栽过的坑（现状地图 §8.5：存储时区与页面时区不一致，无法在代码层自动发现）。
 * {@code InsightsWindowTest} 有一条用例扫描本文件源码，确认没有出现 {@code systemDefault}。</p>
 *
 * <p><b>窗口定义（定死，不要"优化"成另一种）</b>：</p>
 * <pre>
 *   今天 D（北京时间），窗口天数 N ∈ {7, 30, 90}
 *   fromInclusive = (D - (N-1)) 00:00 北京  → UTC
 *   toExclusive   = (D + 1)     00:00 北京  → UTC      ← 明日零点，左闭右开
 *   prevFromInclusive = fromInclusive - N 天
 *   prevToExclusive   = fromInclusive
 * </pre>
 * <p>取 {@code D-(N-1)} 而不是 {@code D-N}：N=7 时窗口恰好覆盖"含今天在内的 7 个自然日"，
 * 与用户在筛选栏上看到的「近 7 天」一致。上一窗口与本期<b>等长且紧邻</b>，
 * 这样"较上期 +3"才是可比的两个 7 天，而不是 7 天比 8 天。</p>
 *
 * @param windowDays       归一后的窗口天数（7 / 30 / 90）
 * @param fromInclusive    窗口下界（含），UTC 瞬时
 * @param toExclusive      窗口上界（不含），UTC 瞬时
 * @param prevFromInclusive 上一窗口下界（含）
 * @param prevToExclusive   上一窗口上界（不含，恰等于 {@code fromInclusive}）
 * @param zoneLabel        日界时区标签，固定 {@code Asia/Shanghai}；页面文案从这里取，前端不硬编码
 */
public record InsightsWindow(
        int windowDays,
        Instant fromInclusive,
        Instant toExclusive,
        Instant prevFromInclusive,
        Instant prevToExclusive,
        String zoneLabel) {

    /**
     * 看板日界时区。<b>唯一时区出口</b>。
     *
     * <p>写成常量而不是配置项：一个部署里的所有用户看的是同一份运营数据，
     * "每个客户自己配时区"会让跨团队对齐时无法复述结论（"你说的 11-26 是哪国的 11-26"）。
     * 真需要多时区，改这里 + 一份迁移即可，不需要提前留配置。</p>
     */
    public static final ZoneId INSIGHTS_ZONE = ZoneId.of("Asia/Shanghai");

    /** 支持的窗口天数。与 {@code InsightsController.SUPPORTED_WINDOW_DAYS} 是同一份规则（见该类注释）。 */
    public static final List<Integer> SUPPORTED_WINDOW_DAYS = List.of(7, 30, 90);

    /**
     * 断言窗口天数合法。
     *
     * @param windowDays 天数
     * @throws BusinessException 400，文案与 API 边界逐字一致（同一句话说两遍，避免两处漂移）
     */
    public static void assertSupported(int windowDays) {
        if (!SUPPORTED_WINDOW_DAYS.contains(windowDays)) {
            throw BusinessException.badRequest("windowDays 仅支持 7 / 30 / 90");
        }
    }

    /**
     * 按"现在"与窗口天数算出窗口。
     *
     * @param windowDays 天数，必须 ∈ {7, 30, 90}
     * @param now        当前时刻（注入而不是 {@code Instant.now()}：测试要能定死"今天"）
     * @return 窗口值对象
     */
    public static InsightsWindow of(int windowDays, Instant now) {
        assertSupported(windowDays);
        LocalDate today = LocalDate.ofInstant(now, INSIGHTS_ZONE);
        LocalDate fromDate = today.minusDays(windowDays - 1L);
        LocalDate toDate = today.plusDays(1);

        Instant fromInclusive = startOfDay(fromDate);
        Instant toExclusive = startOfDay(toDate);
        // 上一窗口与本期等长、紧邻收取：N 天 vs N 天，环比才可比
        Instant prevFromInclusive = startOfDay(fromDate.minusDays(windowDays));
        Instant prevToExclusive = fromInclusive;

        return new InsightsWindow(windowDays, fromInclusive, toExclusive,
                prevFromInclusive, prevToExclusive, INSIGHTS_ZONE.getId());
    }

    /**
     * 某天北京时间 00:00 对应的瞬时。
     *
     * @param date 北京时间的日期
     * @return UTC 瞬时
     */
    private static Instant startOfDay(LocalDate date) {
        return date.atStartOfDay(INSIGHTS_ZONE).toInstant();
    }

    /**
     * 该瞬时是否落在 {@code [fromInclusive, toExclusive)} 内。
     *
     * @param instant 待判瞬时（null 视为不在窗口内）
     * @return 命中为 true
     */
    public boolean contains(Instant instant) {
        return instant != null && !instant.isBefore(fromInclusive) && instant.isBefore(toExclusive);
    }

    /**
     * 该瞬时是否落在上一窗口内。
     *
     * @param instant 待判瞬时（null 视为不在）
     * @return 命中为 true
     */
    public boolean containsPrevious(Instant instant) {
        return instant != null && !instant.isBefore(prevFromInclusive) && instant.isBefore(prevToExclusive);
    }

    /**
     * 窗口下界再往前推若干天 —— Q-AUDIT 的 {@code lookbackFrom}。
     *
     * <p>用途：停留时长由相邻两条审计之差算出，窗口内第一条流转的"上一跳"通常落在窗口之前。
     * 不往前推的话，每条需求的第一段停留全部丢失（样本偏少，见设计 §3.2 M5 的偏差②）。</p>
     *
     * @param days 回溯天数（{@code app.insights.dwell-lookback-days}，默认 90）
     * @return 回溯后的下界（仍按北京时间零点对齐，保证同日边界一致）
     */
    public Instant fromMinusDays(int days) {
        LocalDate fromDate = LocalDate.ofInstant(fromInclusive, INSIGHTS_ZONE).minusDays(days);
        return startOfDay(fromDate);
    }

    /**
     * 从某时刻起"已过去多少天"（用于等待时长，1 位小数由展示层决定）。
     *
     * @param since 起点
     * @param asOf  截止时刻
     * @return 天数（可为小数；{@code asOf} 早于 {@code since} 时返回 0 而不是负数）
     */
    public static double daysBetween(Instant since, Instant asOf) {
        if (since == null || asOf == null) {
            return 0.0;
        }
        long seconds = Duration.between(since, asOf).toSeconds();
        return seconds <= 0 ? 0.0 : seconds / 86_400.0;
    }
}
